package org.sportiduino.app;

import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;
import android.os.SystemClock;

import org.sportiduino.app.sportiduino.StationLink;

/**
 * Receives commands from a base station when the phone emulates a card
 */
public class StationApduService extends HostApduService {
    public static final StationLink LINK = new StationLink(SystemClock::elapsedRealtime);

    @Override
    public byte[] processCommandApdu(byte[] apdu, Bundle extras) {
        return LINK.process(apdu);
    }

    @Override
    public void onDeactivated(int reason) {
        LINK.linkLost();
    }
}
