package org.sportiduino.app;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.nfc.Tag;
import android.nfc.tech.MifareClassic;
import android.nfc.tech.MifareUltralight;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;

import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.RadioButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.text.HtmlCompat;
import androidx.preference.PreferenceManager;

import org.sportiduino.app.databinding.FragmentStationSettingsBinding;
import org.sportiduino.app.sportiduino.Card;
import org.sportiduino.app.sportiduino.CardAdapter;
import org.sportiduino.app.sportiduino.CardMifareClassic;
import org.sportiduino.app.sportiduino.CardMifareUltralight;
import org.sportiduino.app.sportiduino.CardType;
import org.sportiduino.app.sportiduino.Config;
import org.sportiduino.app.sportiduino.MasterCard;
import org.sportiduino.app.sportiduino.ReadWriteCardException;
import org.sportiduino.app.sportiduino.State;
import org.sportiduino.app.sportiduino.StationLink;
import org.sportiduino.app.sportiduino.Util;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Timer;
import java.util.TimerTask;

import static org.sportiduino.app.ViewUtils.initCaretEndOnFocus;
import static org.sportiduino.app.ViewUtils.setCaretEnd;
import static org.sportiduino.app.sportiduino.Constants.OPERATED_YEAR_MIN;
import static org.sportiduino.app.sportiduino.Util.checkOperatedYearMin;

public class FragmentStationSettings extends NfcFragment implements StationLink.Listener {
    private static final String PREF_WITHOUT_CARDS = "station_without_cards";
    // The station answers an APDU only after our response, so don't slow it down by updating the screen
    private static final int UI_DELAY_MS = 50;
    // The station turns off its field for a while to measure the battery voltage
    private static final int LINK_LOST_DELAY_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable linkLostMessage = this::showLinkLost;
    private FragmentStationSettingsBinding binding;
    private Password password = Password.defaultPassword();
    private ArrayList<RadioButton> listRadioButtons;
    private CardType cardType = CardType.UNKNOWN;
    Calendar wakeupTime = Calendar.getInstance();
    private int timerCount;
    private Timer timer;
    private SharedPreferences.OnSharedPreferenceChangeListener preferenceChangeListener;
    private View currentView;
    private int countdownTimer;
    private View activeNumberMasterCardView;
    private Context appContext;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        if (appContext == null) {
            appContext = context.getApplicationContext();
        }
    }

    @Override
    public void onStop() {
        super.onStop();

        if (timer != null) {
            timer.cancel();
        }
    }

    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater, ViewGroup container,
            Bundle savedInstanceState
    ) {
        binding = FragmentStationSettingsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }


    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        currentView = view;

        binding.textViewNfcInfo.setText(R.string.bring_card);

        SharedPreferences sharedPref = PreferenceManager.getDefaultSharedPreferences(requireActivity());
        updatePasswordFromSharedPreferences(sharedPref);
        updateCountdownTimerFromSharedPreferences(sharedPref);

        preferenceChangeListener = (sharedPreferences, key) -> {
            if (key.equals("password")) {
                updatePasswordFromSharedPreferences(sharedPreferences);
            } else if (key.equals("countdown_timer")) {
                updateCountdownTimerFromSharedPreferences(sharedPreferences);
            }
        };
        sharedPref.registerOnSharedPreferenceChangeListener(preferenceChangeListener);

        int count = binding.radioGroup.getChildCount();
        listRadioButtons = new ArrayList<>();

        for (int i = 0; i < count; ++i) {
            final View v = binding.radioGroup.getChildAt(i);

            if (v instanceof RadioButton) {
                RadioButton rb = (RadioButton) v;
                listRadioButtons.add(rb);
                rb.setOnClickListener(rbClickListener);
            }
        }

        if (PhoneCardMode.isSupported(requireActivity())) {
            binding.checkBoxWithoutCards.setChecked(sharedPref.getBoolean(PREF_WITHOUT_CARDS, false));
        } else {
            binding.checkBoxWithoutCards.setVisibility(View.GONE);
        }
        binding.checkBoxWithoutCards.setOnCheckedChangeListener((v, checked) -> {
            sharedPref.edit().putBoolean(PREF_WITHOUT_CARDS, checked).apply();
            if (checked) {
                stopCardReading();
                startStationLink();
            } else {
                stopStationLink();
                startCardReading();
            }
            updateLabels();
        });
        updateLabels();

        initCaretEndOnFocus(binding.editTextStationNumber);
        binding.editTextStationNumber.setFilters(new InputFilter[]{new MinMaxFilter(1, 255)});

        binding.editTextStationNumber.addTextChangedListener(editTextStationNumberTextChangedLister);

        binding.buttonStart.setOnClickListener(buttonClickListener);
        binding.buttonFinish.setOnClickListener(buttonClickListener);
        binding.buttonClear.setOnClickListener(buttonClickListener);
        binding.buttonCheck.setOnClickListener(buttonClickListener);

        binding.textViewWakeupDate.setPaintFlags(binding.textViewWakeupDate.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        binding.textViewWakeupDate.setOnClickListener(dateClickListener);

        binding.textViewWakeupTime.setPaintFlags(binding.textViewWakeupTime.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        binding.textViewWakeupTime.setOnClickListener(timeClickListener);

        updateWakeupTime();
        
        ArrayAdapter<Config.ActiveModeDuration> adapter = new ArrayAdapter<>(requireActivity(),
                android.R.layout.simple_spinner_item, Config.ActiveModeDuration.values());
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        binding.spinnerActiveTime.setAdapter(adapter);
        binding.spinnerActiveTime.setSelection(1);

        binding.spinnerAntennaGain.setAdapter(new ArrayAdapter<>(requireActivity(),
                android.R.layout.simple_spinner_item, Config.AntennaGain.realValues()));
        binding.spinnerAntennaGain.setSelection(2);

        initCaretEndOnFocus(binding.newPassword1);
        initCaretEndOnFocus(binding.newPassword2);
        initCaretEndOnFocus(binding.newPassword3);

        binding.newPassword1.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});
        binding.newPassword2.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});
        binding.newPassword3.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});

        initCaretEndOnFocus(binding.mpNewPassword1);
        initCaretEndOnFocus(binding.mpNewPassword2);
        initCaretEndOnFocus(binding.mpNewPassword2);

        binding.mpNewPassword1.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});
        binding.mpNewPassword2.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});
        binding.mpNewPassword3.setFilters(new InputFilter[]{new MinMaxFilter(0, 255)});
    }

    private boolean isWithoutCards() {
        return binding.checkBoxWithoutCards.isChecked();
    }

    @Override
    protected boolean isCardReadingEnabled() {
        return !isWithoutCards();
    }

    private void updateLabels() {
        boolean direct = isWithoutCards();
        binding.textViewNfcInfo.setText(direct ? R.string.bring_phone_to_station : R.string.bring_card);
        binding.textViewAction.setText(direct ? R.string.station_command : R.string.write);
        binding.radioButtonMasterGetState.setText(direct ? R.string.command_state : R.string.state_master_card);
        binding.radioButtonMasterTime.setText(direct ? R.string.command_time : R.string.time_master_card);
        binding.radioButtonMasterNumber.setText(direct ? R.string.command_number : R.string.number_master_card);
        binding.radioButtonMasterSleep.setText(direct ? R.string.command_sleep : R.string.sleep_master_card);
        binding.radioButtonMasterBackup.setText(direct ? R.string.command_log : R.string.backup_master_card);
        binding.radioButtonMasterPassword.setText(direct ? R.string.command_password : R.string.password_master_card);
        binding.radioButtonMasterAuthPassword.setText(
                direct ? R.string.command_auth_password : R.string.auth_password_master_card);
        binding.radioButtonMasterConfig.setText(direct ? R.string.command_config : R.string.config_master_card);
        if (!direct) {
            binding.textViewStationResult.setVisibility(View.GONE);
        }
    }

    private void startStationLink() {
        StationApduService.LINK.setListener(this);
        PhoneCardMode.enable(requireActivity());
    }

    private void stopStationLink() {
        StationApduService.LINK.setListener(null);
        handler.removeCallbacksAndMessages(null);
        binding.progressBar.setVisibility(View.GONE);
        PhoneCardMode.disable(requireActivity());
    }

    @Override
    public void onPause() {
        if (isWithoutCards()) {
            stopStationLink();
        }
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        handler.removeCallbacksAndMessages(null);
    }

    // StationLink.Listener methods are called by the APDU service in the main thread

    @Override
    public byte[] getCommand() {
        if (cardType == CardType.UNKNOWN) {
            return null;
        }
        MasterCard masterCard = getMasterCard(null);
        if (masterCard == null) {
            return null;
        }
        if (cardType == CardType.MASTER_SET_TIME) {
            masterCard.dataForWriting = MasterCard.packTimeForStation(System.currentTimeMillis());
        }
        return masterCard.toStationCommand();
    }

    @Override
    public void onCommandSent() {
        handler.removeCallbacks(linkLostMessage);
        handler.postDelayed(() -> {
            binding.textViewStationResult.setVisibility(View.GONE);
            binding.progressBar.setVisibility(View.VISIBLE);
            binding.textViewNfcInfo.setText(R.string.station_dont_remove_phone);
        }, UI_DELAY_MS);
    }

    @Override
    public void onLogProgress(int recordCount) {
        handler.removeCallbacks(linkLostMessage);
        if (recordCount % 90 == 0) {
            handler.postDelayed(() -> binding.textViewNfcInfo.setText(
                    getString(R.string.station_log_progress, recordCount)), UI_DELAY_MS);
        }
    }

    @Override
    public void onLinkLost() {
        handler.removeCallbacks(linkLostMessage);
        handler.postDelayed(linkLostMessage, LINK_LOST_DELAY_MS);
    }

    @Override
    public void onFinished(StationLink.Result result) {
        handler.removeCallbacks(linkLostMessage);
        // Remember the moment to compare it with the station clock
        State state = result.state == null ? null : new State(result.state);
        String stateStr = state == null ? "" : state.toString();
        handler.postDelayed(() -> showStationResult(result, state, stateStr), UI_DELAY_MS);
    }

    private void showLinkLost() {
        binding.progressBar.setVisibility(View.GONE);
        binding.textViewNfcInfo.setText(Util.error(getString(R.string.station_link_lost), currentView));
    }

    private void showStationResult(StationLink.Result result, State state, String stateStr) {
        binding.progressBar.setVisibility(View.GONE);
        if (result.status != StationLink.Status.OK) {
            binding.textViewNfcInfo.setText(Util.error(getStationError(result.status), currentView));
            return;
        }
        binding.textViewNfcInfo.setText(Util.ok(getString(R.string.station_command_done), currentView));
        if (state == null) {
            return;
        }
        CharSequence text;
        switch (result.commandType) {
            case MASTER_GET_STATE:
                text = HtmlCompat.fromHtml(stateStr.replace("\n", "<br/>"),
                        HtmlCompat.FROM_HTML_MODE_LEGACY);
                break;
            case MASTER_READ_BACKUP:
                text = MasterCard.logToString(state.getStationNumber(), result.log);
                break;
            default:
                text = getString(R.string.station_no_) + state.getStationNumber() + "\n"
                        + getString(R.string.station_clock) + " " + Util.dformat.format(state.getClock());
                if (result.commandType == CardType.MASTER_SLEEP) {
                    text = text + "\n" + getString(R.string.wakeup_time_) + " "
                            + Util.dformat.format(state.getWakeupTime());
                }
                break;
        }
        binding.textViewStationResult.setText(text);
        binding.textViewStationResult.setVisibility(View.VISIBLE);
        binding.scrollView.post(() ->
                binding.scrollView.smoothScrollTo(0, binding.textViewStationResult.getTop()));
    }

    private String getStationError(StationLink.Status status) {
        switch (status) {
            case WRONG_PASSWORD:
                return getString(R.string.station_wrong_password);
            case CLOCK_ERROR:
                return getString(R.string.station_clock_error);
            case NO_LOG:
                return getString(R.string.station_no_log);
            default:
                return getString(R.string.station_command_failed);
        }
    }

    void setActiveNumberMasterCardView(View v) {
        activeNumberMasterCardView = v;

        activeNumberMasterCardView.setSelected(true);
    }

    void unsetActiveNumberMasterCardView() {
        if (activeNumberMasterCardView != null) {
            activeNumberMasterCardView.setSelected(false);
        }
    }

    View.OnClickListener dateClickListener = new View.OnClickListener() {
        @Override
        public void onClick(View v) {
            int year = wakeupTime.get(Calendar.YEAR);
            int month = wakeupTime.get(Calendar.MONTH);
            int day = wakeupTime.get(Calendar.DAY_OF_MONTH);

            wakeupTime.set(OPERATED_YEAR_MIN, 0, 1);
            DatePickerDialog datePickerDialog = new DatePickerDialog(getActivity(), dateSetListener, year, month, day);
            datePickerDialog.getDatePicker().setMinDate(wakeupTime.getTimeInMillis());
            datePickerDialog.show();
        }
    };

    View.OnClickListener timeClickListener = new View.OnClickListener() {
        @Override
        public void onClick(View v) {
            int hour = wakeupTime.get(Calendar.HOUR_OF_DAY);
            int minute = wakeupTime.get(Calendar.MINUTE);

            new TimePickerDialog(getActivity(), timeSetListener, hour, minute,
                    android.text.format.DateFormat.is24HourFormat(getActivity())).show();
        }
    };

    TimePickerDialog.OnTimeSetListener timeSetListener = (view, hourOfDay, minute) -> {
        wakeupTime.set(Calendar.HOUR_OF_DAY, hourOfDay);
        wakeupTime.set(Calendar.MINUTE, minute);
        wakeupTime.set(Calendar.SECOND, 0);
        updateWakeupTime();
    };

    DatePickerDialog.OnDateSetListener dateSetListener = (view, year, month, day) -> {
        wakeupTime.set(Calendar.YEAR, year);
        wakeupTime.set(Calendar.MONTH, month);
        wakeupTime.set(Calendar.DAY_OF_MONTH, day);
        updateWakeupTime();
    };

    private void updatePasswordFromSharedPreferences(SharedPreferences sharedPreferences) {
        String passwordStr = sharedPreferences.getString("password", Password.defaultPassword().toString());
        this.password = Password.fromString(passwordStr);

        binding.newPassword1.setText(String.valueOf(password.getValue(0)));
        binding.newPassword2.setText(String.valueOf(password.getValue(1)));
        binding.newPassword3.setText(String.valueOf(password.getValue(2)));

        binding.mpNewPassword1.setText(String.valueOf(password.getValue(0)));
        binding.mpNewPassword2.setText(String.valueOf(password.getValue(1)));
        binding.mpNewPassword3.setText(String.valueOf(password.getValue(2)));
    }

    private void updateCountdownTimerFromSharedPreferences(SharedPreferences sharedPreferences) {
        int defaultValue = appContext.getResources().getInteger(R.integer.countdown_timer_default);
        this.countdownTimer = sharedPreferences.getInt("countdown_timer", defaultValue);
    }

    private void updateWakeupTime() {
        binding.textViewWakeupDate.setText(DateFormat.getDateInstance().format(wakeupTime.getTime()));
        binding.textViewWakeupTime.setText(DateFormat.getTimeInstance(DateFormat.SHORT).format(wakeupTime.getTime()));
    }

    View.OnClickListener rbClickListener = (View v) -> {
        RadioButton rb = (RadioButton) v;
        rbChecked(rb);
    };

    @Override
    public void onResume() {
        super.onResume();

        if (isWithoutCards()) {
            startStationLink();
        }

        for (RadioButton rb : listRadioButtons) {
            if (rb.isChecked()) {
                rbChecked(rb);
            }
        }
    }

    private void rbChecked(RadioButton rb) {
        if (listRadioButtons.contains(rb) && binding.textViewNfcInfo.getText().toString().isEmpty()) {
            binding.textViewNfcInfo.setText(R.string.bring_card);
        }
        if (isWithoutCards()) {
            binding.textViewNfcInfo.setText(R.string.bring_phone_to_station);
        }
        binding.layoutStationNumber.setVisibility(View.GONE);
        binding.layoutWakeupTime.setVisibility(View.GONE);
        binding.layoutPassword.setVisibility(View.GONE);
        binding.layoutAuthPassword.setVisibility(View.GONE);
        binding.layoutConfig.setVisibility(View.GONE);
        int rbId = rb.getId();
        if (rbId == R.id.radio_button_master_get_state) {
            cardType = CardType.MASTER_GET_STATE;
        } else if (rbId == R.id.radio_button_master_time) {
            cardType = CardType.MASTER_SET_TIME;
        } else if (rbId == R.id.radio_button_master_number) {
            cardType = CardType.MASTER_SET_NUMBER;
            binding.layoutStationNumber.setVisibility(View.VISIBLE);
        } else if (rbId == R.id.radio_button_master_sleep) {
            cardType = CardType.MASTER_SLEEP;
            binding.layoutWakeupTime.setVisibility(View.VISIBLE);
        } else if (rbId == R.id.radio_button_master_password) {
            cardType = CardType.MASTER_PASSWORD;
            binding.layoutPassword.setVisibility(View.VISIBLE);
        } else if (rbId == R.id.radio_button_master_auth_password) {
            cardType = CardType.MASTER_AUTH_PASSWORD;
            binding.layoutAuthPassword.setVisibility(View.VISIBLE);
            NtagAuthKey authKey = NtagAuthKeyManager.getAuthKey(requireActivity());
            binding.masterAuthPassword.setText(authKey.toString());
        } else if (rbId == R.id.radio_button_master_config) {
            cardType = CardType.MASTER_CONFIG;
            binding.layoutConfig.setVisibility(View.VISIBLE);
        } else if (rbId == R.id.radio_button_master_backup) {
            cardType = CardType.MASTER_READ_BACKUP;
        } else {
            cardType = CardType.UNKNOWN;
        }
    }

    TextWatcher editTextStationNumberTextChangedLister = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}

        @Override
        public void afterTextChanged(Editable s) {
            unsetActiveNumberMasterCardView();

            try {
                int id = Integer.parseInt(s.toString());

                if (id == Config.START_STATION) {
                    setActiveNumberMasterCardView(binding.buttonStart);
                } else if (id == Config.FINISH_STATION) {
                    setActiveNumberMasterCardView(binding.buttonFinish);
                } else if (id == Config.CHECK_STATION) {
                    setActiveNumberMasterCardView(binding.buttonCheck);
                } else if (id == Config.CLEAR_STATION) {
                    setActiveNumberMasterCardView(binding.buttonClear);
                }
            } catch (NumberFormatException e) {
                // do nothing
            }
        }
    };

    View.OnClickListener buttonClickListener = (View view) -> {
        Button b = (Button) view;
        int id = b.getId();
        int stationNumber = -1;

        if (id == R.id.button_start) {
            stationNumber = Config.START_STATION;
        } else if (id == R.id.button_finish) {
            stationNumber = Config.FINISH_STATION;
        } else if (id == R.id.button_check) {
            stationNumber = Config.CHECK_STATION;
        } else if (id == R.id.button_clear) {
            stationNumber = Config.CLEAR_STATION;
        }

        unsetActiveNumberMasterCardView();

        if (stationNumber != -1) {
            binding.editTextStationNumber.setText(String.valueOf(stationNumber));
            setCaretEnd(binding.editTextStationNumber);

            setActiveNumberMasterCardView(view);
        }
    };

    @Override
    public void onNewTagDetected(Tag tag) {
        if (cardType == CardType.UNKNOWN) {
            return;
        }
        String[] techList = tag.getTechList();
        CardAdapter adapter = null;
        for (String s : techList) {
            if (s.equals(MifareClassic.class.getName())) {
                adapter = new CardMifareClassic(MifareClassic.get(tag));
            } else if (s.equals(MifareUltralight.class.getName())) {
                NtagAuthKey authKey = NtagAuthKeyManager.getAuthKey(requireActivity());
                adapter = new CardMifareUltralight(MifareUltralight.get(tag), authKey);
            }
            if (adapter != null) {
                MasterCard masterCard = getMasterCard(adapter);
                if (masterCard == null) {
                    return;
                }
                new WriteCardTask(masterCard).execute();
                break;
            }
        }
    }

    @Nullable
    private MasterCard getMasterCard(CardAdapter adapter) {
        MasterCard masterCard = new MasterCard(adapter, cardType, password);

        if (binding.radioButtonMasterGetState.isChecked()) {
            masterCard.dataForWriting = MasterCard.packGetState();
        } else if (binding.radioButtonMasterNumber.isChecked()) {
            String str = binding.editTextStationNumber.getText().toString();
            int stationNumber;
            try {
                stationNumber = Integer.parseInt(str);
            } catch (NumberFormatException e) {
                stationNumber = 0;
            }
            if (stationNumber == 0) {
                binding.textViewNfcInfo.setText(R.string.insert_station_number);
                return null;
            }
            masterCard.dataForWriting = MasterCard.packStationNumber(stationNumber);
        } else if (binding.radioButtonMasterTime.isChecked()) {
            if (!checkOperatedYearMin()) {
                binding.textViewNfcInfo.setText(Util.error(getString(R.string.incorrect_device_date), currentView));
                return null;
            }
            Calendar c = Calendar.getInstance();
            c.add(Calendar.SECOND, countdownTimer);
            masterCard.dataForWriting = MasterCard.packTime(c);
        } else if (binding.radioButtonMasterSleep.isChecked()) {
            masterCard.dataForWriting = MasterCard.packTime(wakeupTime);
        } else if (binding.radioButtonMasterPassword.isChecked()) {
            Password password;
            try {
                password = new Password(Integer.parseInt(binding.mpNewPassword1.getText().toString()),
                    Integer.parseInt(binding.mpNewPassword2.getText().toString()),
                    Integer.parseInt(binding.mpNewPassword3.getText().toString()));
            } catch (NumberFormatException e) {
                binding.textViewNfcInfo.setText(R.string.insert_correct_password);
                return null;
            }
            masterCard.dataForWriting = MasterCard.packNewPassword(password);
        } else if (binding.radioButtonMasterAuthPassword.isChecked()) {
            NtagAuthKey authKey = NtagAuthKeyManager.getAuthKey(requireActivity());
            masterCard.dataForWriting = MasterCard.packAuthPassword(authKey);
        } else if (binding.radioButtonMasterConfig.isChecked()) {
            Config config = new Config();
            config.stationCode = 0;  // if 0 don't change code of station
            config.activeModeDuration = (Config.ActiveModeDuration) binding.spinnerActiveTime.getSelectedItem();
            config.startAsCheck = binding.checkBoxStartFinish.isChecked();
            config.checkCardInitTime = binding.checkBoxInitTime.isChecked();
            config.autoSleep = binding.checkBoxAutoSleep.isChecked();
            config.antennaGain = (Config.AntennaGain) binding.spinnerAntennaGain.getSelectedItem();
            try {
                config.password = new Password(Integer.parseInt(binding.newPassword1.getText().toString()),
                    Integer.parseInt(binding.newPassword2.getText().toString()),
                    Integer.parseInt(binding.newPassword3.getText().toString()));
            } catch (NumberFormatException e) {
                binding.textViewNfcInfo.setText(R.string.insert_correct_password);
                return null;
            }
            masterCard.dataForWriting = config.pack();
        }
        return masterCard;
    }

    private void startCountdownTimer() {
        if (timer != null) {
            timer.cancel();
        }
        timer = new Timer();
        CountdownTimerTask countdownTimerTask = new CountdownTimerTask();
        timerCount = countdownTimer;
        timer.scheduleAtFixedRate(countdownTimerTask, 0, 1000);
    }

    class CountdownTimerTask extends TimerTask {

        @Override
        public void run() {
            requireActivity().runOnUiThread(() -> {
                String timerStr = String.valueOf(timerCount);
                if (timerCount < 0) {
                    timer.cancel();
                    timer = null;
                    binding.textViewTimer.setVisibility(View.GONE);
                    binding.textViewTimer.setText("");
                } else {
                    if (timerCount == 0) {
                        timerStr = getString(R.string.beep);
                    }
                    binding.textViewTimer.setText(timerStr);
                    binding.textViewTimer.setVisibility(View.VISIBLE);
                    --timerCount;
                }
            });
        }
	}

    class WriteCardTask extends AsyncTask<Void, Void, Boolean> {
        final private Card card;

        WriteCardTask(Card card) {
            this.card = card;
        }

        @Override
        protected void onPreExecute() {
            binding.textViewNfcInfo.setText(R.string.writing_card_dont_remove_it);
            binding.progressBar.setVisibility(View.VISIBLE);
        }

        @Override
        protected Boolean doInBackground(Void... params) {
            try {
                card.write();
                return true;
            } catch (ReadWriteCardException e) {
                return false;
            }
        }

        @Override
        protected void onPostExecute(Boolean result) {
            binding.progressBar.setVisibility(View.GONE);
            if (result) {
                binding.textViewNfcInfo.setText(Util.ok(getString(R.string.data_written_to_card_successfully), currentView));
                if (binding.radioButtonMasterTime.isChecked()) {
                    startCountdownTimer();
                }
            } else {
                binding.textViewNfcInfo.setText(Util.error(getString(R.string.writing_card_failed), currentView));
            }
        }
    }
}
