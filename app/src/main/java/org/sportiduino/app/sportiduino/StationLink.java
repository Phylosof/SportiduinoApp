package org.sportiduino.app.sportiduino;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Phone side of the direct link with a base station (firmware v3.12 or greater).
 * The phone emulates a card, so the station sends commands (APDU) and the phone answers.
 * There are no Android dependencies here to make it testable on a PC.
 */
public class StationLink {
    /** F0 "SPORTIDUINO" 01, see also res/xml/station_apdu_service.xml */
    public static final byte[] APP_ID = {(byte) 0xF0, 'S', 'P', 'O', 'R', 'T', 'I', 'D', 'U', 'I', 'N', 'O', 1};
    public static final byte PROTO_VERSION = 1;

    public static final int COMMAND_SIZE = 16;
    public static final int STATE_SIZE = 20;

    private static final int INS_SELECT = 0xA4;
    private static final int INS_GET_COMMAND = 0x10;
    private static final int INS_RESULT = 0x20;
    private static final int INS_LOG = 0x30;

    private static final int SW_OK = 0x9000;
    private static final int SW_WRONG_LENGTH = 0x6700;
    private static final int SW_NOT_SELECTED = 0x6985;
    private static final int SW_APP_NOT_FOUND = 0x6A82;
    private static final int SW_WRONG_INS = 0x6D00;

    private static final int LOG_RECORD_SIZE = 6;

    /**
     * The same command is sent to the same station again only after a break.
     * It should be greater than the time of beeps and battery check on the station.
     */
    static final long REPEAT_INTERVAL_MS = 6000;

    public enum Status {
        OK(0),
        WRONG_PASSWORD(1),
        UNKNOWN_COMMAND(2),
        CLOCK_ERROR(3),
        NO_LOG(4),
        WRONG_PARAMETER(5),
        UNKNOWN_ERROR(-1);

        private final int code;

        Status(int code) {
            this.code = code;
        }

        static Status byCode(int code) {
            for (Status status : values()) {
                if (status.code == code) {
                    return status;
                }
            }
            return UNKNOWN_ERROR;
        }
    }

    public static class LogRecord {
        public final int cardNumber;
        public final long timestamp;

        LogRecord(int cardNumber, long timestamp) {
            this.cardNumber = cardNumber;
            this.timestamp = timestamp;
        }
    }

    public static class Result {
        public final CardType commandType;
        public final Status status;
        /** Station state in the format of State master card or null */
        public final byte[][] state;
        /** Log records from new to old */
        public final List<LogRecord> log;

        Result(CardType commandType, Status status, byte[][] state, List<LogRecord> log) {
            this.commandType = commandType;
            this.status = status;
            this.state = state;
            this.log = log;
        }
    }

    public interface Listener {
        /** Returns 4 pages of a master card or null if there is nothing to do */
        byte[] getCommand();

        void onCommandSent();

        void onLogProgress(int recordCount);

        void onFinished(Result result);

        void onLinkLost();
    }

    public interface Clock {
        long elapsedMillis();
    }

    private final Clock clock;
    private Listener listener;

    private boolean selected = false;
    private long lastContact = 0;

    private byte[] command;
    private int commandId = 0;
    private int stationId = 0;
    private boolean finished = true;
    private int logAddress = -1;
    private final List<LogRecord> log = new ArrayList<>();

    public StationLink(Clock clock) {
        this.clock = clock;
    }

    public synchronized void setListener(Listener listener) {
        this.listener = listener;
        command = null;
        finished = true;
    }

    public synchronized byte[] process(byte[] apdu) {
        if (apdu == null || apdu.length < 5 || apdu.length < 5 + (apdu[4] & 0xFF)) {
            return response(SW_WRONG_LENGTH);
        }
        int ins = apdu[1] & 0xFF;
        byte[] data = Arrays.copyOfRange(apdu, 5, 5 + (apdu[4] & 0xFF));

        if (ins == INS_SELECT) {
            selected = Arrays.equals(data, APP_ID);
            return selected ? response(SW_OK, PROTO_VERSION) : response(SW_APP_NOT_FOUND);
        }
        if (!selected) {
            return response(SW_NOT_SELECTED);
        }
        switch (ins) {
            case INS_GET_COMMAND:
                return processGetCommand(data);
            case INS_RESULT:
                return processResult(apdu[2] & 0xFF, apdu[3] & 0xFF, data);
            case INS_LOG:
                return processLog(toUint16(apdu[2], apdu[3]), data);
            default:
                return response(SW_WRONG_INS);
        }
    }

    public synchronized void linkLost() {
        selected = false;
        if (!finished && listener != null) {
            listener.onLinkLost();
        }
    }

    private byte[] processGetCommand(byte[] data) {
        if (data.length < 8) {
            return response(SW_WRONG_LENGTH);
        }
        byte[] newCommand = listener == null ? null : listener.getCommand();
        if (newCommand == null || newCommand.length != COMMAND_SIZE) {
            return response(SW_OK);
        }

        int newStationId = toUint16(data[4], data[5]) << 16 | toUint16(data[6], data[7]);
        long now = clock.elapsedMillis();
        boolean isNew = !isSameCommand(command, newCommand) || newStationId != stationId;
        if (finished && now - lastContact > REPEAT_INTERVAL_MS) {
            isNew = true;
        }
        lastContact = now;
        if (!isNew && finished) {
            return response(SW_OK);
        }
        if (isNew) {
            commandId = (commandId + 1) & 0xFF;
            stationId = newStationId;
            finished = false;
            logAddress = -1;
            log.clear();
        }
        command = newCommand;

        byte[] answer = new byte[1 + COMMAND_SIZE];
        answer[0] = (byte) commandId;
        System.arraycopy(newCommand, 0, answer, 1, COMMAND_SIZE);
        if (getCommandType() == CardType.MASTER_READ_BACKUP && logAddress >= 0) {
            // Continue reading
            answer[1 + 8] = 1;
            answer[1 + 9] = (byte) (logAddress >> 8);
            answer[1 + 10] = (byte) logAddress;
        }
        listener.onCommandSent();
        return response(SW_OK, answer);
    }

    private byte[] processLog(int address, byte[] data) {
        lastContact = clock.elapsedMillis();
        // The station repeats data if it hasn't received the answer
        if (!finished && address != logAddress) {
            logAddress = address;
            for (int i = 0; i + LOG_RECORD_SIZE <= data.length; i += LOG_RECORD_SIZE) {
                log.add(new LogRecord(toUint16(data[i], data[i + 1]),
                        toUint32(data, i + 2)));
            }
            if (listener != null) {
                listener.onLogProgress(log.size());
            }
        }
        return response(SW_OK);
    }

    private byte[] processResult(int id, int status, byte[] data) {
        lastContact = clock.elapsedMillis();
        if (finished || id != commandId) {
            return response(SW_OK);
        }
        finished = true;

        byte[][] state = null;
        if (data.length >= STATE_SIZE) {
            state = new byte[STATE_SIZE / 4][];
            for (int i = 0; i < state.length; ++i) {
                state[i] = Arrays.copyOfRange(data, 4 * i, 4 * i + 4);
            }
        }
        if (listener != null) {
            listener.onFinished(new Result(getCommandType(), Status.byCode(status), state,
                    Collections.unmodifiableList(new ArrayList<>(log))));
        }
        return response(SW_OK);
    }

    private CardType getCommandType() {
        return CardType.byValue(command[1] & 0xFF);
    }

    private static boolean isSameCommand(byte[] a, byte[] b) {
        if (a == null || b == null) {
            return false;
        }
        // The current time is always different
        int size = CardType.byValue(b[1] & 0xFF) == CardType.MASTER_SET_TIME ? 8 : COMMAND_SIZE;
        return Arrays.equals(Arrays.copyOf(a, size), Arrays.copyOf(b, size));
    }

    private static int toUint16(byte high, byte low) {
        return (high & 0xFF) << 8 | (low & 0xFF);
    }

    private static long toUint32(byte[] data, int offset) {
        return (long) toUint16(data[offset], data[offset + 1]) << 16 | toUint16(data[offset + 2], data[offset + 3]);
    }

    private static byte[] response(int statusWord, byte... data) {
        byte[] result = Arrays.copyOf(data, data.length + 2);
        result[data.length] = (byte) (statusWord >> 8);
        result[data.length + 1] = (byte) statusWord;
        return result;
    }
}
