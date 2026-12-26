package com.example.root.ffttest2;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioTrack;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.RadioGroup;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;


import net.yslibrary.android.keyboardvisibilityevent.KeyboardVisibilityEvent;
import net.yslibrary.android.keyboardvisibilityevent.KeyboardVisibilityEventListener;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.widget.NestedScrollView;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;

import com.jjoe64.graphview.GraphView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutionException;
import java.util.Set;

import org.pytorch.IValue;
import org.pytorch.LiteModuleLoader;
import org.pytorch.Module;
import org.pytorch.Tensor;
import org.pytorch.torchvision.TensorImageUtils;
import org.pytorch.Device;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// for json
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends AppCompatActivity implements SensorEventListener {

    // ********************************** Start App Variable Definition **********************************
    String[] perms = new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.CAMERA};

    private static SensorManager sensorManager;
    private Sensor accelerometer;
    private Sensor gyroscope;
    static Activity av;
    static boolean started=false;
    /**
     * True while a SendChirpAsyncTask is running as the acoustic listener. Kept
     * separate from {@link #started}, which is also set for one-shot transmit
     * tasks, so receiver re-arming never starts a second microphone loop.
     */
    static boolean acousticTaskRunning=false;

    // these can be put into constants
    public static ImageView mImageView;
    public static ImageView mImageView2;

    private Button runModelButton;
    private ProgressBar mProgressBar;
    private Bitmap mBitmap = null;
    private Module mModule = null;

    private int currentIndex = 0;
    private String defaultModelName = "lite_optimized_seg_240p.ptl";
    private String defaultServiceName = "Seg Fish Low Res";

    private int defaultPosition = 0;

    private String[] allFiles;
    private String[] imageFiles;
    private String[] ptlFiles;

    private String currentModelName = "";

    private Button buttonRestart;
    private Button resizeButton;
    private EditText widthEditText;
    private EditText heightEditText;
    private Integer currentWidth;
    private Integer currentHeight;
    // see http://host.robots.ox.ac.uk:8080/pascal/VOC/voc2007/segexamples/index.html for the list of classes with indexes
    private Spinner modelSpinner;

    private TextView fishCountTextView;
    private TextView inferenceTimeTextView;
    private TextView fishExistTextView;
    private static final int CLASSNUM = 2;
    private int compressImageSize = 256;
    private Random random = new Random();
    private boolean isShouldRandom = false;
    private int recover_round = 1;

    // ********************************** End App Variable Definition **********************************


    // ********************************** Start App Methods (Later can be put into separate classes) **********************************

    public static int findIndex(String[] array, String target) {
        for (int i = 0; i < array.length; i++) {
            if (array[i].equals(target)) {
                return i;
            }
        }
        return 0; // Element not found
    }

    private void resizeImage() {
        // Get user input for new width and height
        String widthStr = widthEditText.getText().toString();
        String heightStr = heightEditText.getText().toString();

        if (!widthStr.isEmpty() && !heightStr.isEmpty()) {
            int newWidth = Integer.parseInt(widthStr);
            int newHeight = Integer.parseInt(heightStr);
            currentWidth = newWidth;
            currentHeight = newHeight;
            displayImage(currentIndex);
        }
    }

    private void displayImageCenterCropWithSize(int index, int targetSize) {

        try {
            String imagePath = imageFiles[index];
            mBitmap = BitmapFactory.decodeStream(getAssets().open(imagePath));
        } catch (IOException e) {
            e.printStackTrace();
        }
        int sourceWidth = mBitmap.getWidth();
        int sourceHeight = mBitmap.getHeight();
        int s = Math.min(sourceWidth, sourceHeight);
        float r = (float)targetSize / s;
        int widthAfterScaled = Math.round(r * sourceWidth);
        Log.d("tbt", ""+widthAfterScaled);
        int heightAfterScaled = Math.round(r * sourceHeight);
        Log.d("tbt", ""+heightAfterScaled);
        mBitmap = Bitmap.createScaledBitmap(mBitmap, widthAfterScaled, heightAfterScaled, true);

        // Calculate the coordinates to center crop the scaled bitmap
        int x = (int)Math.round((widthAfterScaled - targetSize) / 2);
        int y = (int)Math.round((heightAfterScaled - targetSize) / 2);
        Log.d("tbt", x+" "+y);


        // Create a new bitmap and draw the center-cropped region
        Bitmap resultBitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(resultBitmap);
        canvas.drawBitmap(mBitmap, -x, -y, null);
        mBitmap = resultBitmap;
        mImageView.setImageBitmap(mBitmap);
    }
    private void displayImage(int index) {
        try {
            // Load the image from the assets folder
            String imagePath = imageFiles[index];
            mBitmap = BitmapFactory.decodeStream(getAssets().open(imagePath));
            mBitmap = Bitmap.createScaledBitmap(mBitmap, currentWidth, currentHeight, true);
            // Display the image in the ImageView
            mImageView.setImageBitmap(mBitmap);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private String[] filterJpgFiles(String[] files) {
        List<String> jpgFiles = new ArrayList<>();
        for (String file : files) {
            if (file.toLowerCase().endsWith(".jpg")) {
                jpgFiles.add(file);
            }
        }
        return jpgFiles.toArray(new String[0]);
    }

    private String[] filterPtlFiles(String[] files) {
        List<String> ptlFiles = new ArrayList<>();
        for (String file : files) {
            if (file.toLowerCase().endsWith(".ptl")) {
                ptlFiles.add(file);
            }
        }
        ptlFiles.add("VQGANEncode");
        ptlFiles.add("VQGANDecode");

        return ptlFiles.toArray(new String[0]);
    }

    private static double sigmoid(double x) {
        return 1 / (1 + Math.exp(-x));
    }

    private static Boolean clf_res_postprocess(float x) {
        if (sigmoid(x) > 0.5)
            return true;
        return false;
    }
    private void showSettingsDialog() {



        // Create the dialog
        final Dialog settingsDialog = new Dialog(this);
        settingsDialog.requestWindowFeature(Window.FEATURE_NO_TITLE); // Remove the title
        settingsDialog.setContentView(R.layout.dialog_settings);

        // Set dialog width to match parent
        if (settingsDialog.getWindow() != null) {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(settingsDialog.getWindow().getAttributes());
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            settingsDialog.getWindow().setAttributes(lp);
        }

        // Populate the spinners
        setupSpinner(settingsDialog, R.id.spinner_role, new String[]{"sender", "receiver"});
        setupSpinner(settingsDialog, R.id.spinner_env, new String[]{"air", "bridge", "pool", "boat"});
        setupSpinner(settingsDialog, R.id.spinner_distance, new String[]{"1m", "3m", "5m", "10m", "15m", "20m"});
        setupSpinner(settingsDialog, R.id.spinner_mobility, new String[]{"static", "slow", "fast"});
        setupSpinner(settingsDialog, R.id.spinner_depth, new String[]{"0dot5m", "1dot5m", "2dot5m", "1m", "2m", "5m"});
        setupSpinner(settingsDialog, R.id.spinner_orientation, new String[]{"0", "90", "180"});
        setupSpinner(settingsDialog, R.id.spinner_times, new String[]{"1", "2", "3", "5", "10", "20", "30"});
        setupSpinner(settingsDialog, R.id.spinner_imagecount, new String[]{"1", "2", "3", "4", "5"});
        setupSpinner(settingsDialog, R.id.spinner_init_time_delay, new String[]{"25", "10", "40", "50", "100"});
        setupSpinner(settingsDialog, R.id.spinner_gap_setting, new String[]{"0", "5", "10", "25", "50"});
        setupSpinner(settingsDialog, R.id.spinner_method_setting, new String[]{"proposed", "ofdmA", "proposed_css", "proposed_ofdmA", "css_ofdmWO","all", "no_ofdmall", "css"});
        setupSpinner(settingsDialog, R.id.spinner_cbsize_setting, new String[]{"4096", "1024", "256"});



        // Display the current time
        TextView currentTimeTextView = settingsDialog.findViewById(R.id.textview_current_time);
        String currentTime = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        currentTimeTextView.setText("Current Time: " + currentTime);

        // Find the finish button
        Button finishButton = settingsDialog.findViewById(R.id.button_finish);

        // Set click listener for the finish button
        finishButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {

                // update computing variables
                // set up gap (default 0)
                if (Constants.ADD_GAP)
                {
                    Constants.Gap = (int)(Constants.Ns_lora * ((float)Constants.gap_from_spinner)/((float)100));
                }

                // set up embedding bytes
                // can be more elegant, e.g., use on change
                if (Constants.codebookSize == "1024") {
                    Constants.EmbeddindBytes = 80;
                    Constants.maxbits = 640;
                } else if (Constants.codebookSize == "256") {
                    Constants.EmbeddindBytes = 64;
                    Constants.maxbits = 512;
                } else if (Constants.codebookSize == "4096") {
                    Constants.EmbeddindBytes = 96;
                    Constants.maxbits = 768;
                }
                else{
                    Constants.EmbeddindBytes = 80;
                    Constants.maxbits = 640;
                }

                // set up sound speed
                if (Constants.datacollection_env == "air") {
                    Constants.soundSpeed = 340; // sound speed in air
                } else {
                    Constants.soundSpeed = 1500; // sound speed in water
                }

                // overwrite the experiment mode. A UFlash photo captured in this
                // app is the image to send: keep the mode the shutter selected,
                // otherwise FINISH would silently replace it with the preloaded
                // dataCollection image.
                if (Constants.uflashOptical && Constants.currentCameraCapture != null) {
                    Utils.log("FINISH: keeping end2endCam for UFlash captured image");
                } else {
                    Constants.expMode = Constants.Experiment.dataCollection;
                }
                Constants.Send_Delay = 5000; // 15 S the actual time is 25S controlled by datacollection_proposed_time

                // build file structure
                Constants.ts = System.currentTimeMillis();
                FileOperations.mkdir(av,Utils.getDirName());
                Utils.update_setup_description();
                for (int i = 1; i <= Constants.datacollection_image_count; i++) {
                    String imagename = "image" + i;
                    FileOperations.mkdir(av,Utils.getImageLevelDirPath(imagename));

                    FileOperations.mkdir(av,Utils.getMethodLevelDirPath(imagename, "proposed"));
                    FileOperations.mkdir(av,Utils.getSetupLevelDirPath(imagename, "proposed", Constants.setup_description));

                    FileOperations.mkdir(av,Utils.getMethodLevelDirPath(imagename, "css"));
                    FileOperations.mkdir(av,Utils.getSetupLevelDirPath(imagename, "css", Constants.setup_description));

                    FileOperations.mkdir(av,Utils.getMethodLevelDirPath(imagename, "ofdm_adapt"));
                    FileOperations.mkdir(av,Utils.getSetupLevelDirPath(imagename, "ofdm_adapt", Constants.setup_description));

                    FileOperations.mkdir(av,Utils.getMethodLevelDirPath(imagename, "ofdm_wo_adapt"));
                    FileOperations.mkdir(av,Utils.getSetupLevelDirPath(imagename, "ofdm_wo_adapt", Constants.setup_description));

                }
                // lock the screen and start the process
                disableUserInput();
                // Dismiss the dialog
                settingsDialog.dismiss();

                // start running
                // record the timestamp for sync when press the finish button
                Constants.datacollection_send_start_time = SystemClock.elapsedRealtime();
                Constants.datacollection_receive_start_time = SystemClock.elapsedRealtime();

                // if Alice run start wrapper
                if (Constants.user == Constants.User.Alice) {
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            startWrapper();
                        }
                    }, Constants.Send_Delay);
                } else if (Constants.user == Constants.User.Bob) {
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            BobstartWrapper();
                        }
                    }, Constants.Send_Delay);
                }

            }
        });

        // Show the dialog
        settingsDialog.show();
    }

    private void setupSpinner(Dialog dialog, int spinnerId, String[] values) {
        Spinner spinner = dialog.findViewById(spinnerId);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        // set default to the first one
        spinner.setSelection(0);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // Setup constants
                switch (spinnerId) {
                    case R.id.spinner_role:
                        Utils.logd("user: " + values[position]);
                        if (values[position] == "sender")
                            Constants.user = Constants.User.Alice;
                        else
                            Constants.user = Constants.User.Bob;
                        break;
                    case R.id.spinner_env:
                        Utils.logd("spinner_env: " + values[position]);
                        Constants.datacollection_env = values[position];
                        if (Constants.datacollection_env == "air") {
                            Constants.soundSpeed = 340;
                        } else {
                            Constants.soundSpeed = 340;
                        }
                        break;
                    case R.id.spinner_distance:
                        Utils.logd("spinner_distance: " + values[position]);
                        Constants.datacollection_distance = values[position];
                        break;
                    case R.id.spinner_mobility:
                        Utils.logd("spinner_mobility: " + values[position]);
                        Constants.datacollection_mobility = values[position];
                        break;
                    case R.id.spinner_depth:
                        Utils.logd("spinner_depth: " + values[position]);
                        Constants.datacollection_depth = values[position];
                        break;
                    case R.id.spinner_orientation:
                        Utils.logd("spinner_orientation: " + values[position]);
                        Constants.datacollection_orientation = values[position];
                        break;
                    case R.id.spinner_times:
                        Utils.logd("spinner_times:: " + values[position]);
                        Constants.datacollection_times = Integer.parseInt(values[position]);
                        break;
                    case R.id.spinner_imagecount:
                        Utils.logd("spinner_imagecount: " + values[position]);
                        Constants.datacollection_image_count = Integer.parseInt(values[position]);
                        break;
                    case R.id.spinner_init_time_delay:
                        Utils.logd("spinner_init_time_delay: " + values[position]);
                        Constants.datacollection_init_delay_time = Integer.parseInt(values[position]);
                        break;
                    case R.id.spinner_gap_setting:
                        Utils.logd("spinner_gap_setting: " + values[position]);
                        Constants.gap_from_spinner = Integer.parseInt(values[position]);
                        if (Constants.ADD_GAP)
                        {
                            Constants.Gap = (int)(Constants.Ns_lora * ((float)Constants.gap_from_spinner)/((float)100));
                        }
                        break;
                    case R.id.spinner_method_setting:
                        Utils.logd("spinner_method_setting: " + values[position]);
                        switch (values[position]) {
                            case "proposed":
                                Constants.all_datacollection_schemes = new String[]{"proposed"};
                                break;
                            case "ofdmA":
                                Constants.all_datacollection_schemes = new String[]{"ofdm_adapt"};
                                break;
                            case "proposed_ofdmA":
                                Constants.all_datacollection_schemes = new String[]{"proposed", "ofdm_adapt"};
                                break;
                            case "css_ofdmWO":
                                Constants.all_datacollection_schemes = new String[]{"css", "ofdm_wo_adapt"};
                                break;
                            case "all":
                                Constants.all_datacollection_schemes = new String[]{"proposed", "css", "ofdm_wo_adapt", "ofdm_adapt"};
                                break;
                            case "no_ofdmall":
                                Constants.all_datacollection_schemes = new String[]{"proposed", "css", "ofdm_adapt"};
                                break;
                            case "proposed_css":
                                Constants.all_datacollection_schemes = new String[]{"proposed", "css"};
                                break;
                            case "css":
                                Constants.all_datacollection_schemes = new String[]{"css"};
                                break;
                            default:
                                Constants.all_datacollection_schemes = new String[]{"proposed"};
                                break;
                        }
                        break;
                    case R.id.spinner_cbsize_setting:
                        Utils.logd("spinner_cbsize_setting: " + values[position]);
                        Constants.codebookSize = values[position];


                        break;

                    default:
                        break;
                }

                // Calculate and Display the estimated time
                TextView estimatedTimeTextView = dialog.findViewById(R.id.textview_estimated_time);
                Utils.update_estimated_time();
                estimatedTimeTextView.setText("Estimated Experiment Time: " + Utils.convertSecondsToTime(Constants.estimated_time_in_second));
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

    }

    public void disableUserInput() {
        if (Constants.overlayView == null) {
            LayoutInflater inflater = (LayoutInflater) getSystemService(LAYOUT_INFLATER_SERVICE);
            Constants.overlayView = inflater.inflate(R.layout.overlay_view, null);

            FrameLayout rootLayout = findViewById(android.R.id.content);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
            );
            rootLayout.addView(Constants.overlayView, params);
            Constants.overlay_textview = findViewById(R.id.overlay_text);
        }
        Constants.overlayView.setVisibility(View.VISIBLE);
    }


    private void load_bitmaps_for_end2endTest() {
        try {
            String[] testEnd2EndImageFiles = getAssets().list("sendTestImages");
            String[] fullPaths = new String[testEnd2EndImageFiles.length];

            // Construct the full path for each file
            for (int i = 0; i < testEnd2EndImageFiles.length; i++) {
                fullPaths[i] = "sendTestImages/" + testEnd2EndImageFiles[i];
            }
            for (String file : fullPaths) {
                int targetSize = compressImageSize;
                Bitmap tempMBitmap = BitmapFactory.decodeStream(getAssets().open(file));
                int sourceWidth = tempMBitmap.getWidth();
                int sourceHeight = tempMBitmap.getHeight();
                int s = Math.min(sourceWidth, sourceHeight);
                float r = (float) targetSize / s;
                int widthAfterScaled = Math.round(r * sourceWidth);
                int heightAfterScaled = Math.round(r * sourceHeight);
                tempMBitmap = Bitmap.createScaledBitmap(tempMBitmap, widthAfterScaled, heightAfterScaled, true);

                // Calculate the coordinates to center crop the scaled bitmap
                int x = (int) Math.round((widthAfterScaled - targetSize) / 2);
                int y = (int) Math.round((heightAfterScaled - targetSize) / 2);
                // Create a new bitmap and draw the center-cropped region
                Bitmap resultBitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(resultBitmap);
                canvas.drawBitmap(tempMBitmap, -x, -y, null);
                tempMBitmap = resultBitmap;
                Constants.testEnd2EndImageBitmaps.add(tempMBitmap);
            }

            // also load testExp image
            String file = "7117_no_fish_2_f000002.jpg"; // TODO: hard coded here
            int targetSize = compressImageSize;
            Bitmap tempMBitmap = BitmapFactory.decodeStream(getAssets().open(file));
            int sourceWidth = tempMBitmap.getWidth();
            int sourceHeight = tempMBitmap.getHeight();
            int s = Math.min(sourceWidth, sourceHeight);
            float r = (float) targetSize / s;
            int widthAfterScaled = Math.round(r * sourceWidth);
            int heightAfterScaled = Math.round(r * sourceHeight);
            tempMBitmap = Bitmap.createScaledBitmap(tempMBitmap, widthAfterScaled, heightAfterScaled, true);

            // Calculate the coordinates to center crop the scaled bitmap
            int x = (int) Math.round((widthAfterScaled - targetSize) / 2);
            int y = (int) Math.round((heightAfterScaled - targetSize) / 2);
            // Create a new bitmap and draw the center-cropped region
            Bitmap resultBitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(resultBitmap);
            canvas.drawBitmap(tempMBitmap, -x, -y, null);
            tempMBitmap = resultBitmap;
            Constants.testExpBitmap = tempMBitmap;

        }  catch(Exception e){
            e.printStackTrace();
        }
        Utils.logd("Length of bitmapList: " + Constants.testEnd2EndImageBitmaps.size());
        Constants.didLoadTestImages = true;
    }

    private void load_all_image_codec_models() {
        try {
//            if (Constants.mEncoder1 == null) {
//                Constants.mEncoder1 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "encoder_optimized.ptl"));
//            }
//            if (Constants.mEncoder2 == null) {
//                Constants.mEncoder2 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "quant_conv_optimized.ptl"));
//            }
//            if (Constants.mEncoder3 == null) {
//                Constants.mEncoder3 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "quantize_optimized.ptl"));
//            }
//
//            // later we can separate encoder and decoder users
//            if (Constants.mDecoder1 == null) {
//                Constants.mDecoder1 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "embedding_optimized.ptl"));
//            }
//            if (Constants.mDecoder2 == null) {
//                Constants.mDecoder2 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "post_quant_conv_optimized.ptl"));
//            }
//            if (Constants.mDecoder3 == null) {
//                Constants.mDecoder3 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "decoder.ptl"));
//            }
//            if (Constants.mEmbedding_256 == null) { // corresponding to mDecoder1
//                Constants.mEmbedding_256 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "embedding_256_optimized.ptl"));
//            }
//
//            if (Constants.mTransformer == null) {
//                Constants.mTransformer = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "transformer_optimized.ptl"));
//            }
//
//            if (Constants.mTransformer_256 == null) {
//                Constants.mTransformer_256 = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), "transformer_2_optimized.ptl"));
//            }

            if (Constants.newEncoder == null) {
                Constants.newEncoder = loadCodecModel("myEncode_optimized.ptl");
            }

            if (Constants.newDecoder == null) {
                Constants.newDecoder = loadCodecModel("myDecode_normal.ptl");
            }
//
//            The recover transformer is deliberately NOT loaded here. It is 709 MB
//            and only the receiver ever touches it (Utils.transformer_recover), so
//            loading it eagerly made startup allocate encoder + decoder + recover
//            together. On a 2.5 GB emulator that put the process into a
//            kill/restart loop before the UI ever settled. Utils.transformer_recover
//            now loads it on first use via ensureRecoverLoaded().
//            if (Constants.newTransformer == null) {
//                Constants.newTransformer = loadCodecModel("myRecover_optimized.ptl");
//            }

        } catch (Exception e) {
            e.printStackTrace();
        }

    }

    /**
     * Load one codec checkpoint, reporting a failure instead of propagating it.
     *
     * These three used to sit in one try/catch, so the first missing file aborted
     * the block and left every model null with nothing but a stack trace in
     * logcat. Loading each independently keeps the remaining models available and
     * makes the missing one obvious.
     *
     * @return the loaded module, or null when the checkpoint is not installed.
     */
    private Module loadCodecModel(String fileName) {
        try {
            Utils.log("Loading codec model " + fileName);
            return LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), fileName));
        } catch (Exception e) {
            Utils.log("Codec model " + fileName + " could not be loaded: " + e.getMessage());
            return null;
        }
    }

    /**
     * True when the generative codec can turn an image into tokens.
     */
    private static boolean isCodecReady() {
        return Constants.newEncoder != null && Constants.newDecoder != null;
    }

    /** Show a short actionable message on the UI thread, at most once per repeat. */
    static void showUserMessage(final Activity av, final String message) {
        if (av == null) {
            return;
        }
        // startMethod runs on every onResume and onstop, so an unfixable condition
        // such as a missing codec re-fires constantly. Replacing a toast that is
        // still queued makes the framework log "Toast already killed", so collapse
        // repeats inside the window instead.
        long now = SystemClock.elapsedRealtime();
        if (message.equals(lastUserMessage) && now - lastUserMessageAt < TOAST_REPEAT_WINDOW_MS) {
            Utils.log("showUserMessage: repeat suppressed: " + message);
            return;
        }
        lastUserMessage = message;
        lastUserMessageAt = now;
        av.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(av, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Minimum gap between two identical toasts, so repeats do not spam. */
    private static final long TOAST_REPEAT_WINDOW_MS = 15000;
    private static String lastUserMessage = null;
    private static long lastUserMessageAt = 0L;

    /**
     * Kept so {@link #onTransmissionComplete} can detach it when reflecting the
     * medium that actually carried the last message.
     * Needed because {@code RadioGroup.check()} does not make one clean
     * transition: it fires the group listener an extra time with the id that was
     * checked <em>before</em> the change, so a programmatic move from optical to
     * acoustic produced three callbacks - optical, acoustic, acoustic - each of
     * which armed and re-bound the receive side. Detaching for the duration
     * leaves one transition, driven explicitly by the caller.
     */
    private static RadioGroup.OnCheckedChangeListener mediumListener;

    /**
     * Show which medium is in charge and whether the router is allowed to change
     * it. The label does not attempt to say why the medium is what it is - that
     * is in the log, where {@code MoE decide} carries the sensor scores behind
     * the decision.
     */
    private void updateMoeStatus() {
        updateMoeStatusOnUi();
    }

    /**
     * Record that a transmission finished and make sure a receiver is listening
     * again.
     *
     * <p>The routing decision itself happens once, at send start, in
     * {@link #startMethod(Activity)}. This method deliberately does not ask the
     * router to choose again: it only reflects the medium that actually carried
     * the message in the UI/last-medium state, then re-arms the receiver. The
     * next send decides from that updated state, so a tie probes the other
     * expert instead of the same one forever.
     *
     * <p>Pass {@code null} from a receiver/listener task. A listener must not
     * move the radio, only restart itself if it finished.
     */
    public static void onTransmissionComplete(final Constants.CommMedium completedOn) {
        Runnable apply = new Runnable() {
            @Override
            public void run() {
                if (Constants.moeEnabled && completedOn != null) {
                    Constants.currentMedium = completedOn;
                    if (av != null) {
                        PreferenceManager.getDefaultSharedPreferences(av)
                                .edit().putString("medium", completedOn.toString()).apply();
                    }
                    RadioGroup group = (av == null) ? null : av.findViewById(R.id.radio_medium);
                    if (group != null) {
                        // Move the radio with the listener detached: RadioGroup
                        // fires an extra callback carrying the previously-checked
                        // id, which would arm and re-bind the receive side twice
                        // for a single switch.
                        group.setOnCheckedChangeListener(null);
                        try {
                            group.check(completedOn == Constants.CommMedium.OPTICAL
                                    ? R.id.radio_optical : R.id.radio_acoustic);
                        } finally {
                            group.setOnCheckedChangeListener(mediumListener);
                        }
                    }
                }
                applyMediumToReceiver();
                updateMoeStatusOnUi();
            }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            apply.run();
        } else if (av != null) {
            av.runOnUiThread(apply);
        } else {
            Utils.log("onTransmissionComplete: no activity to re-arm the receiver");
        }
        Utils.log("Transmission finished on " + (completedOn == null ? "receiver" : completedOn)
                + "; next send will route from medium " + Constants.currentMedium);
    }

    /**
     * Clear the bookkeeping for a finished task. Only the task that is still
     * current may clear the flags, otherwise an old task completing after a new
     * one started would make the UI think nothing is running.
     */
    static void markTaskFinished(AsyncTask<?, ?, ?> task) {
        if (Constants.task != task) {
            return;
        }
        Constants.task = null;
        started = false;
        acousticTaskRunning = false;
        Utils.log("task finished; receiver flags cleared");
    }

    /** Refresh the status label; must run on the UI thread. */
    private static void updateMoeStatusOnUi() {
        if (av == null) {
            return;
        }
        TextView status = av.findViewById(R.id.textview_moe_status);
        if (status != null) {
            String mode = Constants.moeEnabled ? "auto" : "manual";
            status.setText("Medium: " + Constants.currentMedium + " (" + mode + ")");
        }
    }

    private void load_all_file_paths(AssetManager assetManager) {
        try {
            allFiles = assetManager.list("");
            imageFiles = filterJpgFiles(allFiles);
            ptlFiles = filterPtlFiles(allFiles);
        } catch (IOException e) {
            e.printStackTrace();
        }
        Utils.logd("Image Files: " + Arrays.toString(imageFiles));
        Utils.logd("Ptl Files: " + Arrays.toString(ptlFiles));
    }


    private Map<Integer, Integer> load_json(String json_path) {
        ObjectMapper objectMapper = new ObjectMapper();
        try {
            // Load JSON file into a Map with String keys
            Map<String, Integer> dataStrKeys = objectMapper.readValue(getAssets().open(json_path), Map.class);

            // Convert the Map to have Integer keys
            Map<Integer, Integer> dataIntKeys = new HashMap<>();
            for (Map.Entry<String, Integer> entry : dataStrKeys.entrySet()) {
                dataIntKeys.put(Integer.parseInt(entry.getKey()), entry.getValue());
            }

            // Access data from the Map with Integer keys
            return dataIntKeys;
//            Utils.logd("Key 1: " + Constants.cb_1024_to_256.get(1));
//            Utils.logd("Key 2: " + Constants.cb_1024_to_256.get(2));
//            Utils.logd("Key 3: " + Constants.cb_1024_to_256.get(3));
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }

    }


    // ********************************** End App Methods (Later can be put into separate classes) **********************************


    // Called when the app is created
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        OfflineLogCollector.start(this);
        Utils.logd("oncreate start");

        // Debug hook: a link check replaces the image payload with a short known
        // pattern so the optical link can be exercised from adb without waiting
        // out a full image burst. Absent by default, so nothing changes unless it
        // is asked for explicitly.
        if (getIntent() != null && getIntent().getBooleanExtra("optical_link_check", false)) {
            Constants.opticalLinkCheck = true;
            Utils.log("optical_link_check launch extra set: optical sends will use the short pattern");
        }
        // Companion flag: whether an armed receiver takes the camera on its own.
        // Checked with hasExtra so that "false" is distinguishable from absent,
        // which matters because the default is true.
        if (getIntent() != null && getIntent().hasExtra("optical_analysis_only")) {
            Constants.opticalAnalysisOnly = getIntent().getBooleanExtra("optical_analysis_only", true);
            Utils.log("optical_analysis_only launch extra: " + Constants.opticalAnalysisOnly);
        }
        // Debug hook: drive the optical symbol duration from adb without touching
        // the on-screen spinner. Snapped onto the shared grid so sender and
        // receiver can never disagree beyond it, and the receiver's demodulator
        // searches the whole grid anyway.
        if (getIntent() != null && getIntent().hasExtra("optical_symbol_ms")) {
            int ms = getIntent().getIntExtra("optical_symbol_ms", Constants.opticalSymbolDurationMs);
            Constants.opticalSymbolDurationMs = Constants.snapSymbolDurationMs(ms);
            Utils.log("optical_symbol_ms launch extra: " + ms + " -> " + Constants.opticalSymbolDurationMs);
        }
        // UFlash-style optical transport. Kept behind a launch extra so the
        // legacy CameraX optical and acoustic paths remain the default.
        if (getIntent() != null && getIntent().getBooleanExtra("uflash_optical", false)) {
            Constants.uflashOptical = true;
            if (getIntent().hasExtra("uflash_bit_ms")) {
                Constants.uflashBitMs = getIntent().getLongExtra(
                        "uflash_bit_ms", UflashConfig.BIT_PERIOD_MS);
            }
            if (getIntent().hasExtra("uflash_exposure_us")) {
                Constants.uflashExposureUs = getIntent().getLongExtra(
                        "uflash_exposure_us", UflashConfig.EXPOSURE_US);
            }
            if (getIntent().hasExtra("uflash_iso")) {
                Constants.uflashIso = getIntent().getIntExtra("uflash_iso", UflashConfig.ISO);
            }
            if (getIntent().hasExtra("uflash_fps")) {
                Constants.uflashFps = getIntent().getIntExtra("uflash_fps", UflashConfig.FPS);
            }
            if (getIntent().hasExtra("uflash_camera_id")) {
                Constants.uflashCameraId = getIntent().getStringExtra("uflash_camera_id");
            }
            Utils.log("uflash_optical launch extra: OOK " + Constants.uflashBitMs
                    + "ms, "
                    + (UflashConfig.useErasureMode(Constants.uflashBitMs)
                            ? "raw/erasure + transformer" : "FEC 7/8")
                    + ", Camera2 manual RX");
        }

        // request permission
        ActivityCompat.requestPermissions(this,
                perms,
                1234);

        // get all image and model filepaths in the assets folder
        AssetManager assetManager = getAssets();
        load_all_file_paths(assetManager);

        // preload bitmaps for end2endTest, only load once
        if (Constants.didLoadTestImages == false) {
            load_bitmaps_for_end2endTest();
        }

        // preload all image code related models
        load_all_image_codec_models();

        // setup ui components
        uiSetup();

        // setup constants
        Constants.setup(this);

        // Load the initial image
        if (imageFiles != null && imageFiles.length > 0) {
            // Display the first image
            resizeImage();
        } else {
            // Handle the case when no images are found
            buttonRestart.setEnabled(false);
            resizeButton.setEnabled(false);
        }

        // set window properties
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);

        // set up some services
        // set up sensor manager
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);

        // setup notification maneger
        NotificationManager notificationManager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && !notificationManager.isNotificationPolicyAccessGranted()) {

            Intent intent = new Intent(
                    android.provider.Settings
                            .ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);

            startActivity(intent);
        }

        // is tts used ?
//        Constants.tts = new TextToSpeech(MainActivity.this, new TextToSpeech.OnInitListener() {
//            @Override
//            public void onInit(int status) {
//                if(status == TextToSpeech.SUCCESS){
//                    int result=Constants.tts.setLanguage(Locale.UK);
//                    if(result==TextToSpeech.LANG_MISSING_DATA ||
//                        result==TextToSpeech.LANG_NOT_SUPPORTED){
//                        Log.e("error", "This Language is not supported");
//                    }
//                }
//                else
//                    Log.e("error", "Initilization Failed!");
//            }
//        });
        Utils.logd("oncreate end");
    }

    private void bindCameraIfPermitted() {
        bindCameraIfPermitted(false, null);
    }

    /**
     * Bind CameraX for a shutter press. Normally skipped under uflash_optical
     * because the UFlash receiver owns Camera2; the capture path calls this
     * with force=true after stopping that receiver.
     */
    private void bindCameraIfPermitted(final boolean force, final Runnable onBound) {
        if (Constants.uflashOptical && !force) {
            // The UFlash receiver owns Camera2 directly, and its torch TX uses
            // CameraManager. Binding CameraX here would keep the camera busy and
            // make both directions fail with a silent "camera in use" error.
            Utils.logd("CameraX binding skipped: UFlash optical transport selected");
            if (onBound != null) {
                onBound.run();
            }
            return;
        }
        if (Constants.cameraProviderFuture == null) {
            if (onBound != null) {
                onBound.run();
            }
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Utils.logd("camera permission not granted yet, camera will be bound once it is granted");
            if (onBound != null) {
                onBound.run();
            }
            return;
        }
        Constants.cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = Constants.cameraProviderFuture.get();
                CameraHelper.bindCamera(cameraProvider, this, mImageView2);
            } catch (ExecutionException | InterruptedException e) {
                Utils.logd("Error getting camera provider: " + e.getMessage());
            }
            if (onBound != null) {
                onBound.run();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    /** Called by CameraHelper after briefly handing the camera over for a photo. */
    public static void bindCameraForCapture(final Runnable onBound) {
        if (!(av instanceof MainActivity)) {
            if (onBound != null) {
                onBound.run();
            }
            return;
        }
        MainActivity activity = (MainActivity) av;
        Runnable bind = new Runnable() {
            @Override
            public void run() {
                // Let the Camera2 receiver finish closing its session first.
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        activity.bindCameraIfPermitted(true, onBound);
                    }
                }, 250);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            bind.run();
        } else {
            activity.runOnUiThread(bind);
        }
    }

    /** Re-arm the UFlash receiver after a capture, if this device is still Bob. */
    public static void rearmReceiverIfNeeded() {
        if (Constants.uflashOptical && Constants.user == Constants.User.Bob) {
            applyMediumToReceiver();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == 1234) {
            boolean audioGranted=false;
            boolean writeGranted=false;
            for (int i = 0; i < permissions.length; i++) {
                String permission = permissions[i];
                int grantResult = grantResults[i];

                if (permission.equals(Manifest.permission.RECORD_AUDIO)) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        audioGranted=true;
                    } else {
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1234);
                    }
                }
                else if (permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        writeGranted=true;
                    } else {
                        requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1234);
                    }
                }
                else if (permission.equals(Manifest.permission.CAMERA)) {
                    // the camera was bound in uiSetup before this permission existed, so bind it now
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        if (Constants.uflashOptical) {
                            uflashStartReceiverIfNeeded();
                        } else {
                            bindCameraIfPermitted();
                        }
                    }
                }
            }
            // remove to solve double sendchirpasynctask
//            if (audioGranted && writeGranted) {
//                Constants.user  = Constants.User.Bob;
//                if (started == false) {
//                    Utils.log("start startmethod from on permission granted");
//                    startMethod(this);
//                }
//            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        FullScreencall();
    }

    @Override
    protected void onDestroy() {
        Utils.logd("destroy!!!");
        OfflineLogCollector.stop();
        super.onDestroy();
    }

    protected void onPause() {
        super.onPause();
        Utils.logd("onpause");
        sensorManager.unregisterListener(this);
        stopMethod();
    }

    protected void onResume() {
        super.onResume();
        Utils.logd("onresume");
        sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
        sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME);
        FullScreencall();

        Constants.user  = Constants.User.Bob;
        if (started == false) {
            Utils.log("start startmethod from onResume");
            startMethod(this);
        }
//        if (Constants.sw12.isChecked() &&
//            ActivityCompat.checkSelfPermission(av, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
//            ActivityCompat.checkSelfPermission(av, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
//            !started) {
//            Constants.user  = Constants.User.Bob;
//            Utils.log("start startmethod from Constants.sw12.isChecked() ");
//
//            startMethod(this);
//        }
    }

    public static void startWrapper() {
        Constants.user = Constants.User.Alice;
        stopMethod();
        Utils.log("start startmethod from startWrapper");
        startMethod(av);
    }

    public static void BobstartWrapper() {
        Constants.user = Constants.User.Bob;
        stopMethod();
        Utils.log("start startmethod from startWrapper");
        startMethod(av);
    }

    public void onstart(View v) {
        // Beitong: Change the button color to RED after it is pressed. Save the default background for recover the button color after sending chirp.
        Constants.defaultBackground = v.getBackground();
        v.setBackgroundColor(Color.RED);
        // Beitong: Recommended by ChatGPT, in this way it will not block the UI Thread
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                startWrapper();
            }
        }, Constants.Send_Delay);

//        try {
//            Thread.sleep(Constants.Send_Delay);
//        }
//        catch (Exception e) {
//            Utils.log(e.getMessage());
//        }
//        startWrapper();
    }

    /**
     * Resolve the bitmap an optical transmission should carry.
     *
     * Mirrors the per-mode choices SendChirpAsyncTask makes for the acoustic path:
     * end2endCam sends the frame the Camera button captured, testExp sends the
     * preloaded base image, and the remaining modes send the first preloaded test
     * image. This deliberately does NOT gate on a "fresh capture" flag, because
     * CameraHelper.takePicture2 only assigns Constants.currentCameraCapture and
     * such a flag would never be set, silently sending the base image instead.
     */
    public static Bitmap resolveSendBitmap() {
        switch (Constants.expMode) {
            case end2endCam:
                return Constants.currentCameraCapture;
            case end2endTest:
            case dataCollection:
                if (Constants.testEnd2EndImageBitmaps != null
                        && !Constants.testEnd2EndImageBitmaps.isEmpty()) {
                    return Constants.testEnd2EndImageBitmaps.get(0);
                }
                return Constants.testExpBitmap;
            case testExp:
            default:
                return Constants.testExpBitmap;
        }
    }

    /** Whether the UFlash Camera2 receiver should be running on this device. */
    private static boolean uflashReceiverShouldRun() {
        return Constants.uflashOptical
                && Constants.user != null
                && Constants.user == Constants.User.Bob;
    }

    /**
     * Hand the camera from CameraX to the UFlash receiver, then arm it.
     * Must be called on the main thread when triggered from a permission
     * callback; CameraHelper.releaseForTorch() handles both cases.
     */
    private static void uflashStartReceiverIfNeeded() {
        if (!uflashReceiverShouldRun()) {
            UflashImageLink.stopReceiver();
            return;
        }
        CameraHelper.releaseForTorch();
        UflashImageLink.startReceiver(av);
    }

    /**
     * Bring the receive side in line with the medium switch, without starting a
     * transmission.
     *
     * <p>Only the receiver role is touched. In the Alice/sender role the medium is
     * applied by {@link #startMethod(Activity)}, which also encodes and sends;
     * calling that from the switch would fire a burst nobody asked for.
     *
     * <p>Switching to optical cancels the acoustic task. {@link SendChirpAsyncTask}
     * is the acoustic listen loop, so leaving it alive means the microphone stays
     * open on a device the user has told us to use light only.
     */
    private static void applyMediumToReceiver() {
        if (Constants.user == null || !Constants.user.equals(Constants.User.Bob)) {
            return;
        }
        // The UFlash transport does not use CameraX or the legacy demodulator.
        // It is selected explicitly by launch extra, so it is not routed by MoE.
        if (Constants.uflashOptical) {
            stopAcousticTask("UFlash optical transport");
            CameraHelper.disarmOpticalReceiver();
            uflashStartReceiverIfNeeded();
            return;
        }
        // The sender and receiver run independent routers, so while the MoE is
        // enabled the receiver cannot know which medium the next sender will
        // choose. Keep both ears open: the microphone loop and the camera
        // demodulator are cheap to run together and whichever message arrives
        // first is decoded.
        if (Constants.moeEnabled) {
            CameraHelper.ensureOpticalReceiverArmed();
            if (!acousticTaskRunning) {
                startAcousticTask(MainActivity.av);
            }
            return;
        }
        // Manual mode keeps the radio a hard veto: only the selected receiver
        // is armed.
        if (Constants.currentMedium == Constants.CommMedium.OPTICAL) {
            stopAcousticTask("medium switched to optical");
            CameraHelper.ensureOpticalReceiverArmed();
        } else {
            CameraHelper.disarmOpticalReceiver();
            if (!acousticTaskRunning) {
                startAcousticTask(MainActivity.av);
            }
        }
    }

    /**
     * Stop the acoustic listen loop if one is running.
     *
     * <p>The flags are cleared as well, otherwise {@link #startMethod(Activity)}
     * would believe the receiver is already listening and refuse to open the
     * microphone again when the user switches back to acoustic.
     */
    private static void stopAcousticTask(String reason) {
        if (!acousticTaskRunning) {
            return;
        }
        AsyncTask<?, ?, ?> task = Constants.task;
        if (task != null) {
            task.cancel(true);
            Constants.task = null;
        }
        acousticTaskRunning = false;
        started = false;
        Constants.work = false;
        Utils.log("stopped acoustic listen loop (" + reason + ")");
    }

    /**
     * Create and launch the acoustic SendChirpAsyncTask.
     *
     * The same task object carries both directions: its Alice branch transmits and
     * its Bob branch listens and decodes. So the receiver needs this launched too,
     * otherwise it never opens the microphone.
     */
    private static void startAcousticTask(Activity av) {
        if (acousticTaskRunning) {
            return;
        }
        started = true;
        acousticTaskRunning = true;
        Constants.ts = System.currentTimeMillis();
        Constants.work = true;
        String formattedNow;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            LocalDateTime now = LocalDateTime.now();
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
            formattedNow = now.format(formatter);
        } else {
            formattedNow = "not_available";
        }
        Constants.task = new SendChirpAsyncTask(av, Constants.mattempts, Constants.sendButton,
                Constants.defaultBackground, Constants.testEnd2EndImageBitmaps, mImageView,
                mImageView2, formattedNow);
        Constants.task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /**
     * Decode a token array recovered by the optical demodulator.
     *
     * This is deliberately the same chain the acoustic receiver runs in
     * SendChirpAsyncTask: recover with the transformer, then decode the image
     * both before and after recovery. Nothing optical-specific happens here, so
     * an optically received image is reconstructed by exactly the same codebook
     * path as an acoustically received one.
     *
     * Runs off the UI thread because both the transformer and the decoder are
     * multi-second forward passes, and ImageAnalysis calls this straight from the
     * camera callback.
     */
    /** Map the Tx-protocol spinner position to the modulation it selects. */
    private static Constants.Modulation modulationFromSpinner(int position) {
        switch (position) {
            case 0: return Constants.Modulation.LoRa;          // Proposed / CSS
            case 1: return Constants.Modulation.OFDM_freq_adapt; // OFDM with adaptation
            case 2: return Constants.Modulation.OFDM_freq_all;   // OFDM without adaptation
            case 3: return Constants.Modulation.Noise;
            case 4: return Constants.Modulation.Chirp;
            default: return null;
        }
    }

    /**
     * Reconstruct the optical image in two independent steps, mirroring the
     * acoustic receiver: the first view is the raw codebook decode of the tokens
     * as received, the second is the same decode after error recovery.
     *
     * <p>The two steps are deliberately separate. A missing or failing recovery
     * checkpoint must not take the simple reconstruction down with it, and a
     * token the demodulator flagged as invalid must be handed to the recovery
     * model as the 4096 erasure marker rather than as a plausible-looking but
     * wrong codeword.
     */
    public static void decodeOpticalTokens(final long[] embeddings, final boolean[] tokenValid) {
        if (embeddings == null || embeddings.length == 0) {
            Utils.log("Optical: no tokens to decode");
            showUserMessage(av, "Optical: no tokens to decode");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                // The receiver may have armed before checkpoints were installed or
                // before a failed startup load was retried. Retry here so a
                // correctly placed decoder is usable without force-stopping.
                if (Constants.newDecoder == null && av instanceof MainActivity) {
                    Utils.log("Optical decode: decoder not loaded, retrying codec load");
                    ((MainActivity) av).load_all_image_codec_models();
                }

                // Step 1: simple reconstruction from the tokens exactly as they
                // arrived. No transformer is needed for this image.
                boolean rawShown = false;
                try {
                    // The optical receiver uses 4096 for erased tokens so the
                    // recovery model knows where the errors were. That symbol is
                    // illegal for the decoder embedding, so the raw view gets a
                    // safe copy while the original array is kept for recovery.
                    long[] rawTokens = Utils.toDecoderSafeTokens(embeddings);
                    rawShown = Utils.decode_image_receiver(rawTokens, mImageView, true);
                    Utils.log("Optical: raw-token decode " + (rawShown ? "succeeded" : "failed")
                            + " for " + rawTokens.length + " tokens");
                    OfflineLogCollector.metric(Constants.uflashOptical ? "UFLASH" : "OPTICAL",
                            "IMAGE_DECODE", "stage=raw success=" + (rawShown ? 1 : 0)
                                    + " token_count=" + rawTokens.length);
                } catch (Throwable t) {
                    Utils.log("Optical raw decode failed: " + t);
                }

                // Step 2: mask the bad symbols and try the recovery model. If the
                // checkpoint is absent or the model throws, the first image is
                // already on screen and the log says what was unavailable.
                boolean recoveredShown = false;
                try {
                    if (Utils.ensureRecoverLoaded()) {
                        long[] masked = Arrays.copyOf(embeddings, embeddings.length);
                        int erasures = 0;
                        if (tokenValid != null) {
                            for (int i = 0; i < masked.length && i < tokenValid.length; i++) {
                                if (!tokenValid[i]) {
                                    masked[i] = Utils.ERASURE_MARKER;
                                    erasures++;
                                }
                            }
                        }
                        Utils.log("Optical recovery input: " + erasures + " erased tokens"
                                + " (4096 marker), raw image " + (rawShown ? "shown" : "not shown"));
                        long[] prediction = Utils.transformer_recover(masked);
                        int changed = 0;
                        if (prediction != null) {
                            for (int i = 0; i < masked.length && i < prediction.length; i++) {
                                if (masked[i] != prediction[i]) changed++;
                            }
                        }
                        Utils.log("Optical recovery output: " + changed + " tokens changed; "
                                + "decoding recovered image");
                        recoveredShown = Utils.decode_image_receiver(prediction, mImageView2, false);
                        Utils.log("Optical: recovered-token decode " + (recoveredShown ? "succeeded" : "failed"));
                        OfflineLogCollector.metric(Constants.uflashOptical ? "UFLASH" : "OPTICAL",
                                "IMAGE_DECODE", "stage=recovered success=" + (recoveredShown ? 1 : 0)
                                        + " erased_tokens=" + erasures
                                        + " changed_tokens=" + changed);
                    } else {
                        Utils.log("Optical recovery skipped: recover model unavailable (raw image "
                                + (rawShown ? "shown" : "not shown") + ")");
                        OfflineLogCollector.metric(Constants.uflashOptical ? "UFLASH" : "OPTICAL",
                                "IMAGE_DECODE", "stage=recovered success=0 reason=model_unavailable");
                    }
                    Utils.log("Receiver_Latency_Str: " + Constants.Receiver_Latency_Str);
                } catch (Throwable t) {
                    Utils.log("Optical recovery image failed (raw image still shown): " + t);
                }

                if (rawShown || recoveredShown) {
                    showUserMessage(av, "Optical image received");
                } else {
                    showUserMessage(av, "Optical tokens received but image decode failed (see logcat)");
                }
            }
        }, "OpticalDecode").start();
    }

    /**
     * Handed to the demodulator; kept static so CameraHelper can attach it
     * without holding a reference to the Activity.
     */
    public static final OpticalReceiver.Listener OPTICAL_TOKENS_LISTENER =
            new OpticalReceiver.Listener() {
                @Override
                public void onOpticalTokensReceived(long[] tokens, boolean[] tokenValid, int errorCount) {
                    Utils.log("Optical: " + tokens.length + " tokens received, "
                            + errorCount + " symbol errors; decoding via the shared codebook path");
                    // A link check is a short pattern, not an image, so its tokens
                    // cannot build a 4096-value embedding. Report what actually
                    // arrived so alignment and threshold can be judged, and do not
                    // push it through the image decoder, which would only fail on
                    // the length check and bury the useful part.
                    if (Constants.opticalLinkCheck) {
                        StringBuilder got = new StringBuilder();
                        for (long t : tokens) {
                            if (got.length() > 0) {
                                got.append(' ');
                            }
                            got.append(t);
                        }
                        Utils.log("Optical link check received tokens: [" + got + "]");
                        return;
                    }
                    decodeOpticalTokens(tokens, tokenValid);
                }
            };

    public static void startMethod(Activity av) {
        // The radio is the last-used medium / tie-breaker, not a hard veto while
        // the MoE is enabled. The router makes exactly one decision per message
        // below; when it is disabled the radio selection is used verbatim.
        Constants.CommMedium medium = Constants.currentMedium;

        // Bob is the receiver role and never transmits. This runs on every
        // onResume, so an optical selection on Bob must not launch a burst.
        if (Constants.user != null && Constants.user.equals(Constants.User.Bob)) {
            Utils.log("Bob is the receiver; arming the receive side for "
                    + (Constants.moeEnabled ? "dual standby" : Constants.currentMedium));
            applyMediumToReceiver();
            return;
        }

        // The UFlash launch extra explicitly selects the optical flash link.
        // Do not let a stale acoustic radio selection silently route this send
        // to the microphone; the manual MoE behaviour stays untouched otherwise.
        if (Constants.uflashOptical && medium != Constants.CommMedium.OPTICAL) {
            Utils.log("uflash_optical forces the flash channel (was " + medium + ")");
            medium = Constants.CommMedium.OPTICAL;
            Constants.currentMedium = medium;
        }

        // Refuse to start a transmission the codec cannot encode. Without the
        // encoder the task produces a zero-length token array, which reaches
        // decode_image and used to abort the process with "Inconsistent data
        // capacity:0 and shape number elements:64".
        // The checkpoints are installed by hand while the app is usually already
        // open. onCreate only attempts the load once, so files copied after that
        // point stay invisible until the process is killed. Retry on Send before
        // reporting them as missing.
        if (!isCodecReady() && av instanceof MainActivity) {
            Utils.log("Codec not loaded at startup; retrying checkpoint load from filesDir");
            ((MainActivity) av).load_all_image_codec_models();
        }
        if (!isCodecReady()) {
            Utils.log("startMethod aborted: generative codec not loaded (encoder="
                    + Constants.newEncoder + ", decoder=" + Constants.newDecoder + ")");
            // The weights are not shipped in the repo, so spell out the fix rather
            // than leaving the user with a silent abort.
            String push = "adb push <dir>/{myEncode_optimized.ptl,myDecode_normal.ptl,"
                    + "myRecover_optimized.ptl} /data/local/tmp/ && adb shell run-as "
                    + (av == null ? "com.example.aquascope" : av.getPackageName())
                    + " cp /data/local/tmp/myEncode_optimized.ptl files/ && adb shell run-as "
                    + (av == null ? "com.example.aquascope" : av.getPackageName())
                    + " cp /data/local/tmp/myDecode_normal.ptl files/ && adb shell run-as "
                    + (av == null ? "com.example.aquascope" : av.getPackageName())
                    + " cp /data/local/tmp/myRecover_optimized.ptl files/";
            Utils.log("Codec checkpoints missing. Install them with: " + push);
            String pkg = av == null ? "com.example.aquascope" : av.getPackageName();
            String filesDir = av == null ? "app filesDir" : av.getFilesDir().getAbsolutePath();
            showUserMessage(av, "Need myEncode_optimized.ptl + myDecode_normal.ptl in "
                    + filesDir + " or Android/data/" + pkg
                    + "/files (see logcat); then press Send again.");
            return;
        }

        // Resolve the image before routing, so nothing is launched that cannot be
        // sent. A link check is exempt: it transmits a known pattern rather than
        // an image, so requiring the shutter first would only get in the way of
        // checking the link.
        Bitmap sendBitmap = resolveSendBitmap();
        if (sendBitmap == null && !Constants.opticalLinkCheck) {
            Utils.log("startMethod aborted: no image to send for mode " + Constants.expMode
                    + " - press CAMERA first to capture the frame");
            // The most common reason a "Send" press looks dead. Without the
            // message the operator is left with "the app stopped transmitting"
            // when it simply has nothing to send, so say so instead.
            showUserMessage(av, "No image to send: press CAMERA first, then Send.");
            return;
        }

        if (Constants.opticalLinkCheck) {
            // A link check exists to exercise the flash path end to end. Routing
            // it to acoustic would test the wrong channel and, with no image to
            // analyse, would also leave the turbidity input stale.
            medium = Constants.CommMedium.OPTICAL;
            Utils.log("startMethod: optical link check forces the flash channel");
        } else if (Constants.moeEnabled) {
            if (sendBitmap != null) SensorFusion.get(av).analyseNow(sendBitmap);
            MoE.Decision decision = MoE.decide(medium, MoE.MessageType.NORMAL);
            medium = decision.medium;
            Constants.currentMedium = medium;
            Utils.log("Send route selected by MoE: " + decision);
        }
        // Modulation is owned by spinner2. Do not force OFDM here: the operator
        // may deliberately select Proposed (LoRa), OFDM without adaptation,
        // Noise or Chirp, and overwriting that made the spinner appear dead.
        // In manual mode re-read the spinner at send time as well, so a stale
        // scheme left behind by a previous mode or experiment cannot silently
        // run OFDM under a "Proposed" selection. dataCollection is exempt: its
        // preset deliberately swaps schemes inside the task.
        if (!Constants.moeEnabled
                && Constants.expMode != Constants.Experiment.dataCollection
                && Constants.spinner2 != null) {
            Constants.Modulation selected = modulationFromSpinner(Constants.spinner2.getSelectedItemPosition());
            if (selected != null && selected != Constants.scheme) {
                Utils.log("startMethod: restoring Tx protocol from spinner2 ("
                        + Constants.scheme + " -> " + selected + ")");
                Constants.scheme = selected;
            }
        }
        // Log the waveform that will actually run. In dataCollection mode the
        // experiment preset inside SendChirpAsyncTask replaces the spinner per
        // scheme, so call that out explicitly instead of leaving a "Proposed"
        // spinner silently running an OFDM collection.
        Utils.log("startMethod: Tx protocol=" + Constants.scheme
                + " equalization=" + Constants.currentEqualizationMethod
                + " experiment=" + Constants.expMode
                + (Constants.expMode == Constants.Experiment.dataCollection
                        ? " (collection preset "
                        + Arrays.toString(Constants.all_datacollection_schemes)
                        + " overrides the spinner inside the task)"
                        : ""));

        if (medium == Constants.CommMedium.OPTICAL) {
            Utils.log("startMethod: sending on the flash channel only ("
                    + (Constants.moeEnabled ? "MoE routed" : "manual selection") + ")");
            started = true;
            Constants.work = true;
            Constants.ts = System.currentTimeMillis();
            Constants.task = new SendOpticalAsyncTask(av, sendBitmap);
            Constants.task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
            return;
        }

        Utils.log("startMethod: sending on the acoustic channel only ("
                + (Constants.moeEnabled ? "MoE routed" : "manual selection") + ")");
        if (Constants.expMode == Constants.Experiment.dataCollection) {
            started = true;
            Constants.work = true;
            String formattedNow = "";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                LocalDateTime now = LocalDateTime.now();
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
                formattedNow = now.format(formatter);
            } else {
                formattedNow = "not_available";
            }
            Constants.task = new SendChirpAsyncTask(av, Constants.mattempts, Constants.sendButton, Constants.defaultBackground, Constants.testEnd2EndImageBitmaps, mImageView, mImageView2, formattedNow);
            Constants.task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        } else {
            started = true;
//            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_FASTEST);
//            sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_FASTEST);

            Constants.ts = System.currentTimeMillis();

            Constants.work = true;
            FileOperations.mkdir(av, Utils.getDirName());
//        FileOperations.writetofile(av, Constants.ts+"", Utils.genName(Constants.SignalType.Timestamp,0)+".txt");

            Constants.tv6.setText(Utils.trimmed_ts());
            String formattedNow = "";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                LocalDateTime now = LocalDateTime.now();
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
                formattedNow = now.format(formatter);
            } else {
                formattedNow = "not_available";
            }
            Constants.task = new SendChirpAsyncTask(av, Constants.mattempts, Constants.sendButton, Constants.defaultBackground, Constants.testEnd2EndImageBitmaps, mImageView, mImageView2, formattedNow);
            Constants.task.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        }
    }



    public void onstop(View v) {
        stopMethod();
        Constants.user  = Constants.User.Bob;
        Utils.log("start startmethod from onstop");
        startMethod(av);
    }

    public static void stopMethod() {
        if (Constants.task != null) {
            Constants.task.cancel(true);
            Constants.task = null;
        }
        if (Constants.uflashOptical) {
            UflashImageLink.stopReceiver();
            UflashImageLink.cancelTransmitter();
        }
        if (Constants.timer!=null) {
            Constants.timer.cancel();
        }

//        sensorManager.unregisterListener(this);
        Constants.work=false;
        Utils.logd("onstop");
        Constants.sensorFlag=false;
//        if (Constants.acc != null && Constants.acc.size() > 0) {
//            FileOperations.writeSensors(this, Constants.ts+".txt");
//        }
        if (Constants._OfflineRecorder!=null) {
            Constants._OfflineRecorder.halt2();
        }
        if (Constants.sp1!=null && Constants.sp1.track1!=null&&
                Constants.sp1.track1.getState()== AudioTrack.STATE_INITIALIZED) {
            Constants.sp1.pause();
        }
        Constants.toggleUI(true);
        started=false;
        acousticTaskRunning=false;
    }

    public void FullScreencall() {
        if(Build.VERSION.SDK_INT > 11 && Build.VERSION.SDK_INT < 19) { // lower api
            View v = this.getWindow().getDecorView();
            v.setSystemUiVisibility(View.GONE);
        } else if(Build.VERSION.SDK_INT >= 19) {
            //for new api versions.
            View decorView = getWindow().getDecorView();
            int uiOptions = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            decorView.setSystemUiVisibility(uiOptions);
        }
    }

    public void clear(View v) {
        Constants.debugPane.setText("");
//        Constants.imgview.setImageBitmap(null);
        inferenceTimeTextView.setText("");
        fishCountTextView.setText("");
        fishExistTextView.setText("");
        Constants.msgview.setText("");
        FullScreencall();
    }

    public static void unreg(Activity av) {
        sensorManager.unregisterListener((MainActivity)av);
    }


    // ********************************** Start App Long Methods **********************************

    // Called when run model button is pressed
    public void run() {
//        if (currentModelName.equals("VQGANEncode")) {
//            float[] mu = {0.0f, 0.0f, 0.0f};
//            float[] std = {1.0f, 1.0f, 1.0f};
//            final Tensor tempInputTensor = TensorImageUtils.bitmapToFloat32Tensor(mBitmap,
//                    mu, std);
//
//
//            // Convert the PyTorch tensor to a float array
//            float[] tempArray = tempInputTensor.getDataAsFloatArray();
//
//            // Apply the operation x = 2 * x - 1 to the float array
//            for (int i = 0; i < tempArray.length; i++) {
//                tempArray[i] = 2.0f * tempArray[i] - 1.0f;
//            }
//
//            // Convert the float array back to a PyTorch tensor
//            Tensor inputTensor = Tensor.fromBlob(tempArray, tempInputTensor.shape()); // Adjust the shape as needed
//            final long startTime = SystemClock.elapsedRealtime();
//            // run model
//            Tensor outTensors = Constants.mEncoder1.forward(IValue.from(inputTensor)).toTensor();
////            final float[] intResult = outTensors.getDataAsFloatArray();
////            Log.d("tbt", Arrays.toString(intResult));
//            outTensors = Constants.mEncoder2.forward(IValue.from(outTensors)).toTensor();
//            outTensors = Constants.mEncoder3.forward(IValue.from(outTensors)).toTensor();
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("tbt",  "inference time (ms): " + inferenceTime);
//            final long[] results = outTensors.getDataAsLongArray();
////            Constants.SegFish = results;
//
//            Log.d("tbt", "result: " + Arrays.toString(results));
//            Log.d("tbt", "result length: " + results.length );
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
////                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime+" ms");
//                }
//            });
//        }
//        else if (currentModelName.equals("VQGANDecode")) {
//            // 1024 codebook
//            // default workable indices
//            long[] indices = new long[] {425,256,854,389,329,972,901,184,969,1019,515,906,172,253,589,928,937,810,966,215,610,720,365,628,856,854,642,92,247,642,558,835,788,601,400,911,417,813,903,610,937,970,462,810,539,417,308,546,761,432,323,172,469,865,1012,663,725,548,873,40,868,548,737,393};
//            // randomly generate indices every two clicks
//            if (isShouldRandom == true) {
//                for (int i = 0; i < indices.length; i++) {
//                    indices[i] = random.nextInt(1024);
//                }
//                isShouldRandom = false;
//            } else {
//                isShouldRandom = true;
//            }
//
//            final long startTime = SystemClock.elapsedRealtime();
//            Tensor inputTensor = Tensor.fromBlob(indices, new long[]{64});
//            Tensor outTensors = Constants.mDecoder1.forward(IValue.from(inputTensor)).toTensor();
////            Log.d("tbt", "shape" + Arrays.toString(outTensors.shape()));
//            final float[] embedding_res = outTensors.getDataAsFloatArray();
//
//            outTensors = Constants.mDecoder2.forward(IValue.from(outTensors)).toTensor();
////            Log.d("tbt", "shape" + Arrays.toString(outTensors.shape()));
//            outTensors = Constants.mDecoder3.forward(IValue.from(outTensors)).toTensor();
////            Log.d("tbt", "shape" + Arrays.toString(outTensors.shape()));
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("tbt",  "inference time (ms): " + inferenceTime);
//
//            final byte[] rgbData = outTensors.getDataAsUnsignedByteArray();
//            int[] argbPixels = new int[compressImageSize * compressImageSize]; // Array to hold ARGB pixel data.
//            int pixelIndex = 0;
//            int argbIndex = 0;
//            for (int y = 0; y < compressImageSize; y++) {
//                for (int x = 0; x < compressImageSize; x++) {
//                    int r = rgbData[pixelIndex++] & 0xFF; // Red component
//                    int g = rgbData[pixelIndex++] & 0xFF; // Green component
//                    int b = rgbData[pixelIndex++] & 0xFF; // Blue component
////                    Log.d("tbt", "r " + rgbData[pixelIndex-3] + " g " + rgbData[pixelIndex-2] + " b " + rgbData[pixelIndex-1]);
//                    // Combine these into an ARGB color with full opacity.
//                    int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
//                    argbPixels[argbIndex++] = argb; // Store the ARGB value in the array.
//                }
//            }
//            mBitmap = Bitmap.createBitmap(argbPixels, compressImageSize, compressImageSize, Bitmap.Config.ARGB_8888);
//
//            Log.d("tbt", "result length: " + rgbData.length );
//
//
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
////                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
//                    mImageView.setImageBitmap(mBitmap);
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime+" ms");
//                }
//            });
//        }
//        else if (currentModelName.equals("transformer_optimized.ptl")) {
//            long[] gt = new long[] {425,256,854,389,329,972,901,184,969,1019,515,906,172,253,589,928,937,810,966,215,610,720,365,628,856,854,642,92,247,642,558,835,788,601,400,911,417,813,903,610,937,970,462,810,539,417,308,546,761,432,323,172,469,865,1012,663,725,548,873,40,868,548,737,393};
//            long[] data = new long[] {425,320,854,388,264,972,965,188,713,1019,515,936,184,253,589,928,1000,810,710,213,610,720,381,628,856,854,646,92,247,642,558,835,784,601,400,907,297,813,902,611,937,970,462,810,571,417,308,546,633,432,323,168,469,865,1012,658,725,544,873,41,868,548,737,393};
//            Tensor inputTensor = Tensor.fromBlob(data, new long[]{1, 64});
//            Tensor inputTensor2 = Tensor.fromBlob(data, new long[]{1, 64});
//            Log.d("tbt", "shape: " + Arrays.toString(inputTensor.shape()));
//            final long startTime = SystemClock.elapsedRealtime();
//            for (int p = 0; p < Constants.recover_round; p++) {
//                IValue result = Constants.mTransformer.forward(IValue.from(inputTensor), IValue.from(inputTensor2));
//                if (result.isTuple()) {
//                    // Get the tuple and extract the tensors
//                    IValue[] outputs = result.toTuple();
//                    Tensor prediction_tensor = outputs[0].toTensor();
//                    Tensor target = outputs[1].toTensor();
//                    long[] prediction = prediction_tensor.getDataAsLongArray();
//                    int differenceCount = 0;
//                    int differenceCount_gt = 0;
//                    for (int i = 0; i < gt.length; i++) {
//                        if (data[i] != gt[i]) {
//                            differenceCount++;
//                        }
//                    }
//                    for (int i = 0; i < gt.length; i++) {
//                        if (prediction[i] != gt[i]) {
//                            differenceCount_gt++;
//                        }
//                    }
////                    Log.d("tbt", "input: " + Arrays.toString(data));
//                    Log.d("tbt", "gt: " + Arrays.toString(gt));
////
//                    Log.d("tbt", "result: " + Arrays.toString(prediction));
//                    Log.d("tbt", "difference count before recovery: " + differenceCount);
//                    Log.d("tbt", "difference count after recovery: " + differenceCount_gt);
//
//                    Log.d("tbt", "result length: " + prediction.length);
//                    inputTensor = Tensor.fromBlob(prediction, new long[]{1, 64});
//                    inputTensor2 = Tensor.fromBlob(prediction, new long[]{1, 64});;
//                }
//            }
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("tbt", "inference time (ms): " + inferenceTime);
//
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
//                    //                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime + " ms");
//                }
//            });
//        }
        if (currentModelName.equals("VQGANEncode")) {
            float[] mu = {0.0f, 0.0f, 0.0f};
            float[] std = {1.0f, 1.0f, 1.0f};
            final Tensor tempInputTensor = TensorImageUtils.bitmapToFloat32Tensor(mBitmap,
                    mu, std);

//            Tensor inputTensor = tempInputTensor; // Adjust the shape as needed
            final long startTime = SystemClock.elapsedRealtime();
            // run model
            Tensor outTensors = Constants.newEncoder.forward(IValue.from(tempInputTensor)).toTensor();
            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
            Log.d("tbt",  "inference time (ms): " + inferenceTime);
            final long[] results = outTensors.getDataAsLongArray();
//            Constants.SegFish = results;

            Log.d("tbt", "result: " + Arrays.toString(results));
            Log.d("tbt", "result length: " + results.length );
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
//                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
                    runModelButton.setEnabled(true);
                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
                    inferenceTimeTextView.setText(inferenceTime+" ms");
                }
            });
        }
        else if (currentModelName.equals("VQGANDecode")) {
            // 1024 codebook
            // default workable indices
            long[] indices = new long[] {2591, 1405, 3845, 1339, 3290, 3343, 3995, 3843, 3336, 1405, 1469, 3393, 1976, 153, 3244, 726, 3927, 3363, 1666, 1987, 3742, 1396, 1531, 816, 156, 2433, 3713, 1359, 3753, 3497, 2845, 608, 214, 3585, 307, 2149, 28, 1717, 57, 2489, 3791, 1128, 160, 1681, 3730, 3360, 2776, 689, 958, 2369, 1318, 1514, 166, 1336, 1901, 3724, 1175, 2145, 3382, 1449, 433, 3813, 1313, 1412};
//             randomly generate indices every two clicks
            if (isShouldRandom == true) {
                for (int i = 0; i < indices.length; i++) {
                    indices[i] = random.nextInt(4096);
                }
                isShouldRandom = false;
            } else {
                isShouldRandom = true;
            }

            final long startTime = SystemClock.elapsedRealtime();
            Tensor inputTensor = Tensor.fromBlob(indices, new long[]{64});
            Tensor outTensors = Constants.newDecoder.forward(IValue.from(inputTensor)).toTensor();
//            Log.d("tbt", "shape" + Arrays.toString(outTensors.shape()));
            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
            Log.d("tbt",  "inference time (ms): " + inferenceTime);

            final byte[] rgbData = outTensors.getDataAsUnsignedByteArray();
            int[] argbPixels = new int[compressImageSize * compressImageSize]; // Array to hold ARGB pixel data.
            int pixelIndex = 0;
            int argbIndex = 0;
            for (int y = 0; y < compressImageSize; y++) {
                for (int x = 0; x < compressImageSize; x++) {
                    int r = rgbData[pixelIndex++] & 0xFF; // Red component
                    int g = rgbData[pixelIndex++] & 0xFF; // Green component
                    int b = rgbData[pixelIndex++] & 0xFF; // Blue component
//                    Log.d("tbt", "r " + rgbData[pixelIndex-3] + " g " + rgbData[pixelIndex-2] + " b " + rgbData[pixelIndex-1]);
                    // Combine these into an ARGB color with full opacity.
                    int argb = 0xFF000000 | (r << 16) | (g << 8) | b;
                    argbPixels[argbIndex++] = argb; // Store the ARGB value in the array.
                }
            }
            mBitmap = Bitmap.createBitmap(argbPixels, compressImageSize, compressImageSize, Bitmap.Config.ARGB_8888);

            Log.d("tbt", "result length: " + rgbData.length );


            runOnUiThread(new Runnable() {
                @Override
                public void run() {
//                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
                    mImageView.setImageBitmap(mBitmap);
                    runModelButton.setEnabled(true);
                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
                    inferenceTimeTextView.setText(inferenceTime+" ms");
                }
            });
        }
        else if (currentModelName.equals("transformer_optimized.ptl")) {
            long[] gt = new long[] {2591, 1405, 3845, 1339, 3290, 3343, 3995, 3843, 3336, 1405, 1469, 3393, 1976, 153, 3244, 726, 3927, 3363, 1666, 1987, 3742, 1396, 1531, 816, 156, 2433, 3713, 1359, 3753, 3497, 2845, 608, 214, 3585, 307, 2149, 28, 1717, 57, 2489, 3791, 1128, 160, 1681, 3730, 3360, 2776, 689, 958, 2369, 1318, 1514, 166, 1336, 1901, 3724, 1175, 2145, 3382, 1449, 433, 3813, 1313, 1412};
            long[] data = new long[] {2591, 1405, 4096, 1339, 3290, 3343, 3995, 3843, 3336, 4096, 1469, 3393, 1976, 153, 3244, 726, 3927, 4096, 1666, 1987, 3742, 1396, 1531, 816, 156, 2433, 3713, 1359, 3753, 3497, 2845, 608, 214, 3585, 307, 2149, 28, 1717, 57, 2489, 3791, 1128, 160, 1681, 3730, 3360, 2776, 689, 958, 2369, 1318, 1514, 166, 1336, 1901, 3724, 1175, 2145, 3382, 1449, 433, 3813, 1313, 1412};
            Tensor inputTensor = Tensor.fromBlob(data, new long[]{64});
            Log.d("tbt", "shape: " + Arrays.toString(inputTensor.shape()));
            final long startTime = SystemClock.elapsedRealtime();
            Tensor result = Constants.newTransformer.forward(IValue.from(inputTensor)).toTensor();

            long[] prediction = result.getDataAsLongArray();
            int differenceCount = 0;
            int differenceCount_gt = 0;
            for (int i = 0; i < gt.length; i++) {
                if (data[i] != gt[i]) {
                    differenceCount++;
                }
            }
            for (int i = 0; i < gt.length; i++) {
                if (prediction[i] != gt[i]) {
                    differenceCount_gt++;
                }
            }
            Log.d("tbt", "gt: " + Arrays.toString(gt));
            Log.d("tbt", "result: " + Arrays.toString(prediction));
            Log.d("tbt", "difference count before recovery: " + differenceCount);
            Log.d("tbt", "difference count after recovery: " + differenceCount_gt);
            Log.d("tbt", "result length: " + prediction.length);

            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
            Log.d("tbt", "inference time (ms): " + inferenceTime);

            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    //                    fishCountTextView.setText(String.valueOf(Math.round(results[0])));
                    runModelButton.setEnabled(true);
                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
                    inferenceTimeTextView.setText(inferenceTime + " ms");
                }
            });
        }
        else if (currentModelName.equals("lite_optimized_count_fish_224_224.ptl")) {

            final Tensor inputTensor = TensorImageUtils.bitmapToFloat32Tensor(mBitmap,
                    TensorImageUtils.TORCHVISION_NORM_MEAN_RGB, TensorImageUtils.TORCHVISION_NORM_STD_RGB);
//            final float[] inputs = inputTensor.getDataAsFloatArray();
//
//            final long startTime = SystemClock.elapsedRealtime();
////        Map<String, IValue> outTensors = mModule.forward(IValue.from(inputTensor)).toDictStringKey();
//            final Tensor outTensors = mModule.forward(IValue.from(inputTensor)).toTensor();
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("ImageSegmentation",  "inference time (ms): " + inferenceTime);
//
//
////        final Tensor outputTensor = outTensors.get("out").toTensor();
//            final Tensor outputTensor = outTensors;
//
//            final float[] results = outputTensor.getDataAsFloatArray();
//            Constants.NumFish = Math.round(results[0]);
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
//                    fishCountTextView.setText(String.valueOf(Constants.NumFish));
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime+" ms");
//                }
//            });
//        }
//        else if (currentModelName.equals("lite_optimized_clf.ptl")) {
//            final Tensor inputTensor = TensorImageUtils.bitmapToFloat32Tensor(mBitmap,
//                    TensorImageUtils.TORCHVISION_NORM_MEAN_RGB, TensorImageUtils.TORCHVISION_NORM_STD_RGB);
//            final float[] inputs = inputTensor.getDataAsFloatArray();
//
//            final long startTime = SystemClock.elapsedRealtime();
////        Map<String, IValue> outTensors = mModule.forward(IValue.from(inputTensor)).toDictStringKey();
//            final Tensor outTensors = mModule.forward(IValue.from(inputTensor)).toTensor();
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("ImageSegmentation",  "inference time (ms): " + inferenceTime);
//
//
////        final Tensor outputTensor = outTensors.get("out").toTensor();
//            final Tensor outputTensor = outTensors;
//
//            final float[] results = outputTensor.getDataAsFloatArray();
//
//            Constants.IsFish = clf_res_postprocess(results[0]);
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
//                    fishExistTextView.setText(clf_res_postprocess(results[0]).toString());
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime+" ms");
//                }
//            });
        }
        else if (currentModelName.equals("deepfish_scripted_optimized.ptl") || currentModelName.equals("lite_optimized_seg_240p.ptl")) {
            final Tensor inputTensor = TensorImageUtils.bitmapToFloat32Tensor(mBitmap,
                    TensorImageUtils.TORCHVISION_NORM_MEAN_RGB, TensorImageUtils.TORCHVISION_NORM_STD_RGB);
//            final float[] inputs = inputTensor.getDataAsFloatArray();
//
//            final long startTime = SystemClock.elapsedRealtime();
////        Map<String, IValue> outTensors = mModule.forward(IValue.from(inputTensor)).toDictStringKey();
//            final Tensor outTensors = mModule.forward(IValue.from(inputTensor)).toTensor();
//            final long inferenceTime = SystemClock.elapsedRealtime() - startTime;
//            Log.d("ImageSegmentation",  "inference time (ms): " + inferenceTime);
//            final Tensor outputTensor = outTensors;
//
//            final float[] scores = outputTensor.getDataAsFloatArray();
//
//            int width = mBitmap.getWidth();
//            int height = mBitmap.getHeight();
////        for (int i = 0; i < width * height; i++) {
////            Log.d("ImageSegmentation",  "class 0 " + scores[i] + " class 1" + scores[i+width*height]);
////        }
//            Log.d("ImageSegmentation",  "outputTensor len: " + scores.length);
//            Log.d("ImageSegmentation",  "bit map width: " + width);
//            Log.d("ImageSegmentation",  "bit map height: " + height);
//            int[] intValues = new int[width * height];
//            for (int j = 0; j < height; j++) {
//                for (int k = 0; k < width; k++) {
//                    int maxi = 0, maxj = 0, maxk = 0;
//                    double maxnum = -Double.MAX_VALUE;
//                    for (int i = 0; i < CLASSNUM; i++) {
//                        float score = scores[i * (width * height) + j * width + k];
//                        if (score > maxnum) {
//                            maxnum = score;
//                            maxi = i; maxj = j; maxk = k;
//                        }
//                    }
//                    if (maxi == 1) {
////                    mBitmap.setPixel(10, 10, Color.GREEN);
//                        intValues[maxj * width + maxk] = 0xFF00FF00;
//                    }
//
//                    else
////                    continue;
//                        intValues[maxj * width + maxk] = 0xFF000000;
////                    intValues[maxj * width + maxk] = int(mBitmap.getColor(maxj, maxk));
//
//                }
//            }
//
//            Bitmap bmpSegmentation = Bitmap.createScaledBitmap(mBitmap, width, height, true);
//            Bitmap outputBitmap = bmpSegmentation.copy(bmpSegmentation.getConfig(), true);
//            outputBitmap.setPixels(intValues, 0, outputBitmap.getWidth(), 0, 0, outputBitmap.getWidth(), outputBitmap.getHeight());
//            final Bitmap transferredBitmap = Bitmap.createScaledBitmap(outputBitmap, mBitmap.getWidth(), mBitmap.getHeight(), true); //
//
//            runOnUiThread(new Runnable() {
//                @Override
//                public void run() {
//                    mImageView.setImageBitmap(transferredBitmap);
//                    runModelButton.setEnabled(true);
//                    mProgressBar.setVisibility(ProgressBar.INVISIBLE);
//                    inferenceTimeTextView.setText(inferenceTime+" ms");
//
//                }
//            });
        }
    }

    public void uiSetup() {

        // *********************** start setup ui components new in image transmission ***********************

        // setup keyboard
        KeyboardVisibilityEvent.setEventListener(
                this,
                new KeyboardVisibilityEventListener() {
                    @Override
                    public void onVisibilityChanged(boolean isOpen) {
                        FullScreencall();
                    }
                });

        Constants.symbol_error_count_view = findViewById(R.id.symbol_error_count);
        Constants.embedding_error_count_view = findViewById(R.id.embedding_error_count);
        mImageView = findViewById(R.id.imageView_fish);
        mImageView2 = findViewById(R.id.imageView_fish2);
        Constants.logswitch = findViewById(R.id.logcontroller);
        Constants.chirptypeswitch = findViewById(R.id.chirptypecontroller);

        Constants.logswitch.setChecked(true); // set default to true which means we want to log
        Constants.chirptypeswitch.setChecked(true);
        // set our new method the default one

        Constants.allowLog = true;

        Constants.logswitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                // Handle switch state change
                if (isChecked) {
                    Utils.log("Log Switch is ON");
                    Constants.allowLog = true;
                } else {
                    Utils.log("Log Switch is OFF");
                    Constants.allowLog = false;
                }
            }
        });

        Constants.chirptypeswitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                // Handle switch state change
                if (isChecked) {
                    Utils.log("Use Linear Chirp");
                    Constants.isLinearChirp = true;
                } else {
                    Utils.log("Use Nonlinear Chirp");
                    Constants.isLinearChirp = false;
                }
            }
        });



//        Constants.frameLayout = findViewById(R.id.frameLayout);
        Constants.preview = findViewById(R.id.previewView);
        Constants.cameraCaptureBtn = findViewById(R.id.cameraCapture);
        Constants.cameraProviderFuture = ProcessCameraProvider.getInstance(this);
        // binds now if camera permission is already granted, otherwise onRequestPermissionsResult binds later
        bindCameraIfPermitted();

        //        CameraHelper.startCamera(this, Constants.cameraTextureView, mImageView2);
        Constants.cameraCaptureBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CameraHelper.takePicture2();
            }
        });

        // Manual medium selection. With the MoE off this is a hard veto: the
        // checked medium is the only one a transmission may use. With the MoE on
        // it is the last-used medium / tie-breaker, and each send asks the router
        // once before transmitting. The selection is still persisted either way,
        // so a receiver comes back up on the medium the operator last chose.
        RadioGroup mediumGroup = findViewById(R.id.radio_medium);
        if (mediumGroup != null) {
            // Publish the current selection before any listener can fire, so a
            // later onResume/startMethod picks the same medium this launch would
            // have. A fresh install has no saved choice and keeps the XML default.
            String savedMedium = PreferenceManager.getDefaultSharedPreferences(this)
                    .getString("medium", "");
            if (savedMedium.equals(Constants.CommMedium.OPTICAL.toString())) {
                Constants.currentMedium = Constants.CommMedium.OPTICAL;
            } else if (savedMedium.equals(Constants.CommMedium.ACOUSTIC.toString())) {
                Constants.currentMedium = Constants.CommMedium.ACOUSTIC;
            } else {
                Constants.currentMedium = mediumGroup.getCheckedRadioButtonId() == R.id.radio_optical
                        ? Constants.CommMedium.OPTICAL
                        : Constants.CommMedium.ACOUSTIC;
            }
            mediumListener = new RadioGroup.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(RadioGroup group, int checkedId) {
                    Constants.currentMedium = checkedId == R.id.radio_optical
                            ? Constants.CommMedium.OPTICAL
                            : Constants.CommMedium.ACOUSTIC;
                    // Remember the choice across launches; a manually-selected
                    // optical receiver must come back up on optical, or the next
                    // session silently listens on the acoustic default again.
                    PreferenceManager.getDefaultSharedPreferences(MainActivity.this)
                            .edit().putString("medium", Constants.currentMedium.toString()).apply();
                    Utils.log("manual medium selection: " + Constants.currentMedium
                            + (Constants.moeEnabled
                            ? " (last-used/tie-breaker; next send routed by MoE)"
                            : " (hard manual veto; MoE routing off)"));
                    updateMoeStatus();
                    // Apply the switch at once rather than waiting for the next
                    // Ready or onResume. Otherwise a receiver left on acoustic
                    // keeps the microphone loop running after the user moves to
                    // optical, and that loop competes for enough CPU to halve the
                    // camera frame rate the demodulator depends on.
                    applyMediumToReceiver();
                }
            };
            mediumGroup.setOnCheckedChangeListener(mediumListener);
            // Match the radio to a restored choice. The listener is detached so a
            // boot-time restore cannot log or re-apply a "manual selection"; the
            // radio is already in the state the rest of onCreate/startMethod will
            // read it as.
            int wantedId = Constants.currentMedium == Constants.CommMedium.OPTICAL
                    ? R.id.radio_optical : R.id.radio_acoustic;
            if (mediumGroup.getCheckedRadioButtonId() != wantedId) {
                mediumGroup.setOnCheckedChangeListener(null);
                mediumGroup.check(wantedId);
                mediumGroup.setOnCheckedChangeListener(mediumListener);
            }
            if (!savedMedium.isEmpty()) {
                Utils.log("saved medium selection restored: " + Constants.currentMedium);
            }
        }

        // Turning this on lets the router choose the medium for each message and
        // keeps the receiver in dual standby. Turning it off restores the radio
        // group as a hard manual veto. The choice is persisted so a field run
        // does not silently return to the other mode after a restart.
        Switch moeSwitch = findViewById(R.id.switch_ml_moe);
        if (moeSwitch != null) {
            Constants.moeEnabled = PreferenceManager.getDefaultSharedPreferences(this)
                    .getBoolean("moe_enabled", Constants.moeEnabled);
            moeSwitch.setChecked(Constants.moeEnabled);
            moeSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    Constants.moeEnabled = isChecked;
                    PreferenceManager.getDefaultSharedPreferences(MainActivity.this)
                            .edit().putBoolean("moe_enabled", isChecked).apply();
                    Utils.log("MoE routing " + (isChecked
                            ? "enabled; each message is routed and the receiver listens on both media"
                            : "disabled; medium stays on the manual selection"));
                    updateMoeStatus();
                    applyMediumToReceiver();
                }
            });
        }
        updateMoeStatus();


        // Resize:
        // Create widgets for image resize feature (width edit text box, height edit text box and resize button)
        widthEditText = findViewById(R.id.editWidth);
        heightEditText = findViewById(R.id.editHeight);
        resizeButton = findViewById(R.id.buttonResize);
        // Set click listener for the resize button
        resizeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // Resize the image based on user input
                resizeImage();
            }
        });

        // Run Model:
        // set listener of the segment button (do model inference with the current displayed image).
        runModelButton = findViewById(R.id.runModelButton);
        mProgressBar = (ProgressBar) findViewById(R.id.progressBar);
        runModelButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                runModelButton.setEnabled(false);
                mProgressBar.setVisibility(ProgressBar.VISIBLE);
                run();
            }
        });

        // Go to Next Image:
        // set listener of the next image button
        buttonRestart = findViewById(R.id.restartButton);
        buttonRestart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // Show the next image
                currentIndex = (currentIndex + 1) % imageFiles.length;
                if (currentModelName.equals("VQGANEncode")) {
                    displayImageCenterCropWithSize(currentIndex, compressImageSize);
                } else {
                    displayImage(currentIndex);
                }
            }
        });

        // Count Fish Text View
        fishCountTextView = findViewById(R.id.fishCount);
        inferenceTimeTextView = findViewById(R.id.inferenceTime);
        fishExistTextView = findViewById(R.id.fishExist);

        // model selector
        if (ptlFiles != null && ptlFiles.length > 0) {
            // get all service names
            Set<String> keySet = Constants.serviceNameToModelMap.keySet();
            String[] allServiceNames = keySet.toArray(new String[0]);

            // Model Selector:
            modelSpinner = findViewById(R.id.modelSpinner);
            ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, allServiceNames);
            spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            modelSpinner.setAdapter(spinnerAdapter);

            defaultPosition = findIndex(allServiceNames, defaultServiceName);
            Log.d("ImageSegmentation", "default position of" + defaultModelName + " is " + defaultPosition);

            modelSpinner.setSelection(defaultPosition);
            modelSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> adapterView, View view, int position, long id) {
                    // Load the selected model
                    currentModelName = Constants.serviceNameToModelMap.get(allServiceNames[position]);
//                    try {
                    Log.d("ImageSegmentation", currentModelName);
                    if (currentModelName.equals("lite_optimized_count_fish_224_224.ptl")) {
                        Constants.IsCountingFish = true;
                        Constants.IsDectectingFish = false;
                        Constants.ImagingFish = false;
                    }
                    else if (currentModelName.equals("lite_optimized_clf.ptl"))
                    {
                        Constants.IsDectectingFish = true;
                        Constants.IsCountingFish = false;
                        Constants.ImagingFish = false;
                    }
                    else if (currentModelName.equals("lite_optimized_seg_240p.ptl"))
                    {
                        Constants.IsDectectingFish = false;
                        Constants.IsCountingFish = false;
                        Constants.ImagingFish = true;
                    }

                    // special handle counting fish
                    if (currentModelName.equals("lite_optimized_count_fish_224_224.ptl") || currentModelName.equals("lite_optimized_clf.ptl")) {
//                            mModule = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), currentModelName));
//                            currentHeight = 224;
//                            currentWidth = 224;
//                            // do we need it?
//                            runOnUiThread(new Runnable() {
//                                @Override
//                                public void run() {
//                                    widthEditText.setText("224");
//                                    heightEditText.setText("224");
//                                }
//                            });
//
//                            resizeImage();
                    } else if (currentModelName.equals("lite_optimized_seg_240p.ptl")) {
//                            mModule = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), currentModelName));
//                            currentHeight = 240;
//                            currentWidth = 426;
//                            // do we need it?
//                            runOnUiThread(new Runnable() {
//                                @Override
//                                public void run() {
//                                    widthEditText.setText("426");
//                                    heightEditText.setText("240");
//                                }
//                            });
//
//                            resizeImage();
                    } else if (currentModelName.equals("VQGANEncode")) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                widthEditText.setText(String.valueOf(compressImageSize));
                                heightEditText.setText(String.valueOf(compressImageSize));
                            }
                        });

                        displayImageCenterCropWithSize(currentIndex, compressImageSize);
                    } else if (currentModelName.equals("VQGANDecode")) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                widthEditText.setText(String.valueOf(compressImageSize));
                                heightEditText.setText(String.valueOf(compressImageSize));
                            }
                        });

                        displayImageCenterCropWithSize(currentIndex, compressImageSize);
                    } else if (currentModelName.equals("transformer_optimized.ptl")) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                widthEditText.setText(String.valueOf(compressImageSize));
                                heightEditText.setText(String.valueOf(compressImageSize));
                            }
                        });
                        displayImageCenterCropWithSize(currentIndex, compressImageSize);

                    } else {
//                            mModule = LiteModuleLoader.load(Utils.assetFilePath(getApplicationContext(), currentModelName));
                    }
//                    } catch (IOException e) {
//                        e.printStackTrace();
//                        finish();
//                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> adapterView) {
                    // Do nothing
                }
            });

        }

        // *********************** end setup ui components new in image transmission ***********************



        Constants.gview = (GraphView) findViewById(R.id.graphProd);
        Constants.gview2 = (GraphView) findViewById(R.id.graphProd);
        Constants.gview3 = (GraphView) findViewById(R.id.graphProd3);
        Constants.gview4 = (GraphView) findViewById(R.id.graphProd4);

        Constants.sw1 = (Switch) findViewById(R.id.switch1);
        Constants.sw2 = (Switch) findViewById(R.id.switch2);
        Constants.sw3 = (Switch) findViewById(R.id.switch3);
        Constants.sw4 = (Switch) findViewById(R.id.switch4);
        Constants.sw5 = (Switch) findViewById(R.id.switch5);
        Constants.sw6 = (Switch) findViewById(R.id.switch6);
        Constants.sw7 = (Switch) findViewById(R.id.switch7);
        Constants.sw8 = (Switch) findViewById(R.id.switch8);
        Constants.sw9 = (Switch) findViewById(R.id.switch9);
        Constants.sw10 = (Switch) findViewById(R.id.switch10);
        Constants.sw11 = (Switch) findViewById(R.id.switch11);
        Constants.sw12 = (Switch) findViewById(R.id.switch12);
        Constants.spinner = (Spinner) findViewById(R.id.spinner);
        Constants.spinner2 = (Spinner) findViewById(R.id.spinner2);
        Constants.spinner3 = (Spinner) findViewById(R.id.spinner3);
        Constants.spinner4 = (Spinner) findViewById(R.id.spinner4);
        Constants.spinner5 = (Spinner) findViewById(R.id.spinner5);
        Constants.spinnerCB = (Spinner) findViewById(R.id.spinnerCB);
        Constants.sendButton = (Button) findViewById(R.id.sendbutton);
        Constants.readyButton = (Button) findViewById(R.id.readyButton);

        // when click, pop up a dialog to ask experiment details
        Constants.readyButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showSettingsDialog();
            }
        });


        ArrayList<String> arrayList = new ArrayList<>();
        arrayList.add("None");
        arrayList.add("4/8");
        arrayList.add("6/8");
        arrayList.add("4/7");


        ArrayAdapter<String> arrayAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList);
        arrayAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinner.setAdapter(arrayAdapter);
        Constants.spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                if (position == 0) {
                    editor.putString("code_rate", Constants.CodeRate.None.toString());
                    Constants.CodeRate_LoRA = 0;
                }
                else if (position == 1) {
                    editor.putString("code_rate", Constants.CodeRate.C4_8.toString());
                    Constants.CodeRate_LoRA = 4;
                }
                else if (position == 2) {
                    editor.putString("code_rate", Constants.CodeRate.C4_6.toString());
                    Constants.CodeRate_LoRA = 2;
                }
                else if (position == 3) {
                    editor.putString("code_rate", Constants.CodeRate.C4_7.toString());
                    Constants.CodeRate_LoRA = 3;
                }
                stopMethod();
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                startMethod(av);
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                editor.commit();
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        ArrayList<String> arrayList2 = new ArrayList<>();
        arrayList2.add("Proposed");
        arrayList2.add("OFDMwiadapt");
        arrayList2.add("OFDMwoadapt");
        arrayList2.add("Noise");
        arrayList2.add("Chirp");
        ArrayAdapter<String> arrayAdapter2 = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList2);
        arrayAdapter2.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinner2.setAdapter(arrayAdapter2);
        // need to stop the current method
        Constants.spinner2.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                //Log.e("snr","pos "+position+"");
                if (position == 0) {
                    editor.putString("Tx protocol", Constants.Modulation.LoRa.toString());
                    Constants.scheme = Constants.Modulation.LoRa;
                    //Constants.et4.setText(Constants.Modulation.LoRa+"");
                }
                else if (position == 1) {
                    editor.putString("Tx protocol", Constants.Modulation.OFDM_freq_adapt.toString());
                    Constants.scheme = Constants.Modulation.OFDM_freq_adapt;
                    //Constants.et4.setText(Constants.Modulation.OFDM_freq_adapt+"");
                }
                else if (position == 2) {
                    editor.putString("Tx protocol", Constants.Modulation.OFDM_freq_all.toString());
                    Constants.scheme = Constants.Modulation.OFDM_freq_all;
                    //Constants.et4.setText(Constants.Modulation.OFDM_freq_all+"");
                }
                else if (position == 3) {
                    editor.putString("Tx protocol", Constants.Modulation.Noise.toString());
                    Constants.scheme = Constants.Modulation.Noise;
                    //Constants.et4.setText(Constants.Modulation.OFDM_freq_all+"");
                }
                else if (position == 4) {
                    editor.putString("Tx protocol", Constants.Modulation.Chirp.toString());
                    Constants.scheme = Constants.Modulation.Chirp;
                    //Constants.et4.setText(Constants.Modulation.OFDM_freq_all+"");
                }
                stopMethod();
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                startMethod(av);
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                editor.commit();
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        ArrayList<String> arrayList3 = new ArrayList<>();
        arrayList3.add("960");
        arrayList3.add("1920");
        arrayList3.add("4800");
        arrayList3.add("9600");

        ArrayAdapter<String> arrayAdapter3 = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList3);
        arrayAdapter3.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinner3.setAdapter(arrayAdapter3);
        Constants.spinner3.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putInt("ns", Integer.parseInt(arrayList3.get(position)));
                Constants.Ns = Integer.parseInt(arrayList3.get(position));
                editor.commit();
                Constants.updateNbins();
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        ArrayList<String> arrayList4 = new ArrayList<>();
        arrayList4.add("testExp");
        arrayList4.add("end2endTest");
        arrayList4.add("end2endCam");
        arrayList4.add("dataCollection");

        ArrayAdapter<String> arrayAdapter4 = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList4);
        arrayAdapter4.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinner4.setAdapter(arrayAdapter4);
        Constants.spinner4.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putInt("expMode", Constants.Experiment.valueOf(arrayList4.get(position)).ordinal());
                // trigger setup, need to clean the code
                if (arrayList4.get(position) == "end2endTest") {
                    try {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                widthEditText.setText(String.valueOf(compressImageSize));
                                heightEditText.setText(String.valueOf(compressImageSize));
                            }
                        });

                        displayImageCenterCropWithSize(currentIndex, compressImageSize);
                    } catch (Exception e) {
                        e.printStackTrace();
                        finish();
                    }
                }
                Constants.expMode = Constants.Experiment.valueOf(arrayList4.get(position));
                stopMethod();
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                startMethod(av);
                try {
                    Thread.sleep(Constants.spinnerStateChangeSleepTime);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                Utils.logd("Current Expmode: " + arrayList4.get(position));
                editor.commit();
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        // new equalization method
        ArrayList<String> arrayList5 = new ArrayList<>();
        arrayList5.add("nouse");
        arrayList5.add("method1_once");
        arrayList5.add("method2_new_freq");
        arrayList5.add("method3_tv_wo_to");
        arrayList5.add("method4_tv_w_to");
        arrayList5.add("method5_tv_w_to_range");

        ArrayAdapter<String> arrayAdapter5 = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList5);
        arrayAdapter5.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinner5.setAdapter(arrayAdapter5);
        // set default
        int defaultPositionSpinner5 = arrayAdapter5.getPosition("method5_tv_w_to_range");
        Constants.spinner5.setSelection(defaultPositionSpinner5);
        Constants.spinner5.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Constants.currentEqualizationMethod = Constants.NewEqualizationMethod.valueOf(arrayList5.get(position));
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        // codebook size
        // step 1 load related codebooks
        Constants.cb_1024_to_256 = load_json("codebook_1024_to_256.json"); // map 1024 to 256
        Constants.cb_256_to_1024 = load_json("codebook_256_to_1024.json"); // map 256 to 1024

        // step 2 add ui
        ArrayList<String> arrayList6 = new ArrayList<>();
        arrayList6.add("1024");
        arrayList6.add("256");
        arrayList6.add("4096");

        ArrayAdapter<String> arrayAdapter6 = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, arrayList6);
        arrayAdapter6.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Constants.spinnerCB.setAdapter(arrayAdapter6);
        // set default
        int defaultPositionSpinnerCB = arrayAdapter6.getPosition("4096");
        Constants.spinnerCB.setSelection(defaultPositionSpinnerCB);
        Constants.spinnerCB.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                Constants.codebookSize = arrayList6.get(position);
                Utils.logd("Codebook Size is set to " + Constants.codebookSize);

                // can be more elegant, e.g., use on change
                if (Constants.codebookSize == "1024") {
                    Constants.EmbeddindBytes = 80;
                    Constants.maxbits = 640;
                } else if (Constants.codebookSize == "256") {
                    Constants.EmbeddindBytes = 64;
                    Constants.maxbits = 512;
                } else if (Constants.codebookSize == "4096") {
                    Constants.EmbeddindBytes = 96;
                    Constants.maxbits = 768;
                } else {
                    Constants.EmbeddindBytes = 80;
                    Constants.maxbits = 640;
                }
            }
            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });

        // Symbol duration for the optical flash link. This is the one knob that
        // directly trades link time against robustness: a symbol must cover at
        // least two camera frames, and the frame rate is set by the scene's
        // brightness through auto-exposure. Both ends read the same shared grid,
        // and the receiver demodulates by searching the grid, so two devices set
        // differently still decode each other.
        ArrayList<String> symbolOptions = new ArrayList<>();
        for (int o : Constants.OPTICAL_SYMBOL_MS_OPTIONS) {
            symbolOptions.add(String.valueOf(o));
        }
        ArrayAdapter<String> symbolAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, symbolOptions);
        symbolAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Spinner symbolSpinner = (Spinner) findViewById(R.id.spinnerSymbolMs);
        symbolSpinner.setAdapter(symbolAdapter);
        int defaultSymbolMs = Constants.snapSymbolDurationMs(Constants.opticalSymbolDurationMs);
        // setSelection() can deliver onItemSelected synchronously or one message
        // later. Counting callbacks is therefore racy; only a real touch may
        // apply a selection. This keeps the startup defaults intact: 300 ms for
        // legacy optical and UflashConfig.BIT_PERIOD_MS (35 ms) for UFlash.
        final boolean[] userTouchedSpinner = {false};
        symbolSpinner.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP) {
                    userTouchedSpinner[0] = true;
                }
                return false;
            }
        });
        symbolSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!userTouchedSpinner[0]) {
                    return;
                }
                int ms = Integer.parseInt(symbolOptions.get(position));
                Constants.opticalSymbolDurationMs = ms;
                PreferenceManager.getDefaultSharedPreferences(MainActivity.this)
                        .edit().putInt("optical_symbol_ms", ms).apply();
                if (Constants.uflashOptical) {
                    // The OOK slot duration is normally 35 ms from UflashConfig;
                    // choosing 17 ms here is an explicit opt-in to the raw
                    // erasure/transformer mode and must re-arm the receiver.
                    Constants.uflashBitMs = ms;
                    Utils.log("UFlash slot duration set to " + ms + "ms ("
                            + (UflashConfig.useErasureMode(ms)
                                    ? "raw/erasure + transformer" : "FEC 7/8") + ")");
                    if (uflashReceiverShouldRun()) {
                        uflashStartReceiverIfNeeded();
                    }
                }
                updateMoeStatus();
                Utils.log("optical symbol duration set to " + ms + "ms");
            }

            @Override
            public void onNothingSelected(AdapterView <?> parent) {
            }
        });
        symbolSpinner.setSelection(symbolOptions.indexOf(String.valueOf(defaultSymbolMs)));

        Constants.et1 = (EditText) findViewById(R.id.editTextNumber);
        Constants.et2 = (EditText) findViewById(R.id.editTextNumber2);
        Constants.et3 = (EditText) findViewById(R.id.editTextNumber3);
        Constants.et4 = (EditText) findViewById(R.id.editTextNumber4);
        Constants.et5 = (EditText) findViewById(R.id.editTextNumber5);
        Constants.et6 = (EditText) findViewById(R.id.editTextNumber6);
        Constants.et7 = (EditText) findViewById(R.id.editTextNumber7);
        Constants.et8 = (EditText) findViewById(R.id.editTextNumber8);
        Constants.et9 = (EditText) findViewById(R.id.editTextNumber9);
        Constants.et10 = (EditText) findViewById(R.id.editTextNumber10);
        Constants.et11 = (EditText) findViewById(R.id.editTextNumber11);
        Constants.et12 = (EditText) findViewById(R.id.editTextNumber12);
        Constants.et13 = (EditText) findViewById(R.id.editTextNumber13);
        Constants.et14 = (EditText) findViewById(R.id.editTextNumber14);
        Constants.et15 = (EditText) findViewById(R.id.editTextNumber15);
        Constants.et17 = (EditText) findViewById(R.id.editTextNumber17);
        Constants.et18 = (EditText) findViewById(R.id.editTextNumber18);
        Constants.et25 = (EditText) findViewById(R.id.editTextNumber25);
        Constants.et26 = (EditText) findViewById(R.id.editTextNumber26);
        Constants.et27 = (EditText) findViewById(R.id.editTextNumber27);

        Constants.tv1 = (TextView) findViewById(R.id.textView);
        Constants.tv2 = (TextView) findViewById(R.id.textView2);
        Constants.tv3 = (TextView) findViewById(R.id.textView3);
        Constants.tv4 = (TextView) findViewById(R.id.textView4);
        Constants.tv5 = (TextView) findViewById(R.id.textView5);
        Constants.debugPane = (TextView) findViewById(R.id.debugPane);
        Constants.tv7 = (TextView) findViewById(R.id.textView7);
        Constants.tv8 = (TextView) findViewById(R.id.textView8);
        Constants.tv9 = (TextView) findViewById(R.id.textView9);
        Constants.tv10 = (TextView) findViewById(R.id.textView10);
        Constants.tv13 = (TextView) findViewById(R.id.textView13);
        Constants.tv14 = (TextView) findViewById(R.id.textView14);
        Constants.tv15 = (TextView) findViewById(R.id.textView15);
        Constants.tv16 = (TextView) findViewById(R.id.textView16);
        Constants.tv17 = (TextView) findViewById(R.id.textView17);
        Constants.tv18 = (TextView) findViewById(R.id.textView18);
        Constants.tv19 = (TextView) findViewById(R.id.textView19);
        Constants.tv20 = (TextView) findViewById(R.id.textView20);
        Constants.tv21 = (TextView) findViewById(R.id.textView21);
        Constants.msgview = (TextView) findViewById(R.id.msg);
//        Constants.imgview = (ImageView) findViewById(R.id.my_image_view);

        Constants.sview = (NestedScrollView) findViewById(R.id.scrollView);
        Constants.tv5.setMovementMethod(new ScrollingMovementMethod());
        Constants.startButton = (Button) findViewById(R.id.button);
        Constants.clearButton = (Button) findViewById(R.id.button2);
        Constants.stopButton = (Button) findViewById(R.id.button3);
        Constants.tv6 = (TextView) findViewById(R.id.textView6);
        av = this;
        // The status label is first written during UI setup, before `av` is
        // assigned, so refresh it now that the static activity reference exists.
        updateMoeStatus();

        //Constants.sw2.setVisibility(View.GONE);
        // Constants.sw3.setVisibility(View.GONE);
        //Constants.sw4.setVisibility(View.GONE);
        //Constants.sw5.setVisibility(View.GONE);
        Constants.sw6.setVisibility(View.GONE);
        Constants.sw7.setVisibility(View.GONE);
        //Constants.sw8.setVisibility(View.GONE);
        Constants.sw9.setVisibility(View.GONE);

        Constants.et2.setVisibility(View.GONE);
//        Constants.et4.setVisibility(View.GONE);
        Constants.et5.setVisibility(View.GONE);
        //Constants.et6.setVisibility(View.GONE);
        //Constants.et7.setVisibility(View.GONE);
        //Constants.et8.setVisibility(View.GONE);
        Constants.et11.setVisibility(View.GONE);
//        Constants.et13.setVisibility(View.GONE);
        Constants.et14.setVisibility(View.GONE);
        Constants.et15.setVisibility(View.GONE);
        Constants.et17.setVisibility(View.GONE);
        Constants.et18.setVisibility(View.GONE);

        Constants.tv2.setVisibility(View.GONE);
        //Constants.tv5.setVisibility(View.GONE);
        Constants.tv7.setVisibility(View.GONE);
        //Constants.tv8.setVisibility(View.GONE);
        //Constants.tv9.setVisibility(View.GONE);
        //Constants.tv10.setVisibility(View.GONE);
        //Constants.tv13.setVisibility(View.GONE);
//        Constants.tv14.setVisibility(View.GONE);
        Constants.tv15.setVisibility(View.GONE);
//        Constants.tv17.setVisibility(View.GONE);
        Constants.tv18.setVisibility(View.GONE);
        Constants.tv19.setVisibility(View.GONE);
        Constants.tv20.setVisibility(View.GONE);
        Constants.tv21.setVisibility(View.GONE);

        //Constants.spinner2.setVisibility(View.GONE);

        Constants.sw1.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                if (isChecked) {
                    editor.putString("user", Constants.User.Alice.toString());
                    Constants.user  = Constants.User.Alice;
                    Constants.sw1.setText(Constants.User.Alice.toString());
                    Constants.sw2.setEnabled(false);
                }
                else {
                    editor.putString("user", Constants.User.Bob.toString());
                    Constants.user  = Constants.User.Bob;
                    Constants.sw1.setText(Constants.User.Bob.toString());
                    Constants.sw2.setEnabled(true);
                }
                editor.commit();
            }
        });

        Constants.sw2.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("decode_data", isChecked);
                Constants.DecodeData  = isChecked;
                editor.commit();
            }
        });

        Constants.sw3.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("test", isChecked);
                Constants.TEST  = isChecked;
                editor.commit();
            }
        });

        Constants.sw4.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("imu", isChecked);
                Constants.imu  = isChecked;
                editor.commit();
            }
        });

        Constants.sw5.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("stereo", isChecked);
                Constants.stereo  = isChecked;
                editor.commit();
            }
        });

        Constants.sw6.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                if (isChecked) {
                    editor.putString("est_sig", Constants.EstSignalType.Chirp.toString());
                    Constants.est_sig = Constants.EstSignalType.Chirp;
                }
                else {
                    editor.putString("est_sig", Constants.EstSignalType.Symbol.toString());
                    Constants.est_sig = Constants.EstSignalType.Symbol;
                }
                Constants.sw6.setText(Constants.est_sig.toString());
                editor.commit();
            }
        });

        Constants.sw7.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("feed_pre", isChecked);
                Constants.feedbackPreamble  = isChecked;
                editor.commit();
            }
        });

        Constants.sw8.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("gap", isChecked);
                Constants.ADD_GAP  = isChecked;
                Constants.updateChirp_Parameters();
                editor.commit();
            }
        });

        Constants.sw9.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("flip_symbol", isChecked);
                Constants.FLIP_SYMBOL  = isChecked;
                editor.commit();
            }
        });

        Constants.sw10.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("naiser", isChecked);
                Constants.NAISER  = isChecked;
                Constants.updateNaiser(MainActivity.av);
                editor.commit();
            }
        });

        Constants.sw11.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                editor.putBoolean("check_sym", isChecked);
                Constants.CHECK_SYM  = isChecked;
                editor.commit();
            }
        });

//        Constants.sw12.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
//            @Override
//            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
//                if (!isChecked) {
//                    stopMethod();
//                }
//                else {
//                    Constants.user  = Constants.User.Bob;
//
//                    startMethod(av);
//                }
//            }
//        });

        Constants.et1.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et1.getText().toString();
                Utils.checkTextInput(Constants.VolumeCandidates, Constants.et1, ss);

                if (Utils.isFloat(ss)) {
                    try {
                        editor.putFloat("volume", Float.parseFloat(ss));
                        editor.commit();
                        Constants.volume = Float.parseFloat(ss);
                    }
                    catch(Exception e) {
                        Log.e(Constants.LOG,e.getMessage());
                    }
                }
            }
        });

//        Constants.et2.addTextChangedListener(new TextWatcher() {
//            @Override
//            public void afterTextChanged(Editable s) {
//            }
//            @Override
//            public void beforeTextChanged(CharSequence s, int start,
//                                          int count, int after) {
//            }
//            @Override
//            public void onTextChanged(CharSequence s, int start,
//                                      int before, int count) {
//                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
//                String ss = Constants.et2.getText().toString();
//                if (Utils.isInteger(ss)) {
//                    editor.putInt("preamble_len", Integer.parseInt(ss));
//                    editor.commit();
//                    Constants.preambleTime = Integer.parseInt(ss);
//                }
//            }
//        });

        Constants.et3.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et3.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("init_sleep", Integer.parseInt(ss));
                    editor.commit();
                    Constants.initSleep = Integer.parseInt(ss);
                }
            }
        });

        // send delay text input
        Constants.et4.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et4.getText().toString();

                Utils.checkTextInput(Constants.SendDelay_Candidates, Constants.et4, ss);

                if (Utils.isInteger(ss)) {
                    editor.putInt("Send_Delay", Integer.parseInt(ss));
                    Constants.Send_Delay = Integer.parseInt(ss);
//                    }
                    editor.commit();
                }
            }
        });

        Constants.et5.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et5.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("nsyms", Integer.parseInt(ss));
                    editor.commit();
                    Constants.Nsyms = Integer.parseInt(ss);
                }
            }
        });

        // bandwidth text input
        Constants.et6.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et6.getText().toString();

                Utils.checkTextInput(Constants.BW_Candidates, Constants.et6, ss);

                if (Utils.isInteger(ss)) {
                    editor.putInt("BW", Integer.parseInt(ss));
                    editor.commit();
                    Constants.BW = Integer.parseInt(ss);
                    Constants.updateChirp_Parameters();
                    //Constants.updateNbins();
                }
            }
        });

        // FC carrier frequency text input
        Constants.et7.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et7.getText().toString();

                Utils.checkTextInput(Constants.FC_Candidates, Constants.et7, ss);

                if (Utils.isInteger(ss)) {
                    editor.putInt("FC", Integer.parseInt(ss));
                    editor.commit();
                    Constants.FC = Integer.parseInt(ss);
                    Constants.updateChirp_Parameters();
                    //Constants.updateNbins();
                }
            }
        });

        // sf text input
        Constants.et8.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et8.getText().toString();

                Utils.checkTextInput(Constants.SF_Candidates, Constants.et8, ss);

                if (Utils.isInteger(ss)) {
                    editor.putInt("SF", Integer.parseInt(ss));
                    editor.commit();
                    Constants.SF = Integer.parseInt(ss);
                    Constants.updateChirp_Parameters();
                }
            }
        });

        // n measurement text input
        Constants.et9.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et9.getText().toString();

                Utils.checkTextInput(Constants.Mattempts_Candidates, Constants.et9, ss);

                if (Utils.isInteger(ss)) {
                    editor.putInt("mattempts", Integer.parseInt(ss));
                    editor.commit();
                    Constants.mattempts = Integer.parseInt(ss);
                }
            }
        });

        Constants.et10.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et10.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("exp_num", Integer.parseInt(ss));
                    editor.commit();
                    Constants.exp_num = Integer.parseInt(ss);
                }
            }
        });
        Constants.et12.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et12.getText().toString();
                if (Utils.isFloat(ss)) {
                    editor.putFloat("scale_factor", Float.parseFloat(ss));
                    editor.commit();
                    Constants.FreAdaptScaleFactor = Float.parseFloat(ss);
                }
            }
        });
        Constants.et13.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et13.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("snr_thresh2_2", Integer.parseInt(ss));
                    editor.commit();
                    Constants.SNR_THRESH2_2 = Integer.parseInt(ss);
                }
            }
        });

        Constants.et14.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et14.getText().toString();
                if (Utils.isFloat(ss)) {
                    editor.putFloat("xcorr_thresh", (float)Double.parseDouble(ss));
                    editor.commit();
                    Constants.MinXcorrVal = Double.parseDouble(ss);
                }
            }
        });

        Constants.et15.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et15.getText().toString();
                if (Utils.isFloat(ss)) {
                    editor.putFloat("xcorr_thresh2", (float)Double.parseDouble(ss));
                    editor.commit();
                    Constants.XCORR_MAX_VAL_HEIGHT_FAC = Double.parseDouble(ss);
                }
            }
        });

        Constants.et17.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et17.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("var_thresh", Integer.parseInt(ss));
                    editor.commit();
                    Constants.VAR_THRESH = Integer.parseInt(ss);
                }
            }
        });
        Constants.et18.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et18.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("xcorr_above_thresh", Integer.parseInt(ss));
                    editor.commit();
                    Constants.XcorrAboveThresh = Integer.parseInt(ss);
                }
            }
        });

        Constants.et25.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et25.getText().toString();
                if (Utils.isFloat(ss)) {
                    editor.putFloat("naiser_thresh", Float.parseFloat(ss));
                    editor.commit();
                    Constants.NaiserThresh = Float.parseFloat(ss);
                }
            }
        });

        Constants.et26.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et26.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("feedback_thresh", Integer.parseInt(ss));
                    editor.commit();
                    Constants.FEEDBACK_SNR_THRESH = Integer.parseInt(ss);
                }
            }
        });

        Constants.et27.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
            }
            @Override
            public void beforeTextChanged(CharSequence s, int start,
                                          int count, int after) {
            }
            @Override
            public void onTextChanged(CharSequence s, int start,
                                      int before, int count) {
                SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(av).edit();
                String ss = Constants.et27.getText().toString();
                if (Utils.isInteger(ss)) {
                    editor.putInt("checksym_snrthresh", Integer.parseInt(ss));
                    editor.commit();
                    Constants.CheckSymSNRThresh = Integer.parseInt(ss);
                }
            }
        });

//        ImageView iv1=(ImageView)findViewById(R.id.imageView);
//        ImageView iv2=(ImageView)findViewById(R.id.imageView2);
//        ImageView iv3=(ImageView)findViewById(R.id.imageView3);
//        ImageView iv4=(ImageView)findViewById(R.id.imageView4);
//        ImageView iv5=(ImageView)findViewById(R.id.imageView5);
//        ImageView iv6=(ImageView)findViewById(R.id.imageView6);
//        ImageView iv7=(ImageView)findViewById(R.id.imageView7);
//        ImageView iv8=(ImageView)findViewById(R.id.imageView8);
//        ImageView iv9=(ImageView)findViewById(R.id.imageView9);
//        ImageView iv10=(ImageView)findViewById(R.id.imageView10);
//        ImageView iv11=(ImageView)findViewById(R.id.imageView11);
//        ImageView iv12=(ImageView)findViewById(R.id.imageView12);
//        ImageView iv13=(ImageView)findViewById(R.id.imageView13);
//        ImageView iv14=(ImageView)findViewById(R.id.imageView14);
//        ImageView iv15=(ImageView)findViewById(R.id.imageView15);
//        ImageView iv16=(ImageView)findViewById(R.id.imageView16);
//        ImageView iv17=(ImageView)findViewById(R.id.imageView17);
//        ImageView iv18=(ImageView)findViewById(R.id.imageView18);
//        ImageView iv19=(ImageView)findViewById(R.id.imageView19);
//        ImageView iv20=(ImageView)findViewById(R.id.imageView20);
//        ImageView iv21=(ImageView)findViewById(R.id.imageView21);
//        ImageView iv22=(ImageView)findViewById(R.id.imageView22);
//        ImageView iv23=(ImageView)findViewById(R.id.imageView23);
//        ImageView iv24=(ImageView)findViewById(R.id.imageView24);
//        ImageView iv25=(ImageView)findViewById(R.id.imageView25);
        Constants.vv = (View)findViewById(R.id.myview);
//
//        if (!Constants.SPEECH_IN) {
//            iv25.setVisibility(View.GONE);
//        }
//
//        iv1.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=1;startWrapper(); }});
//        iv2.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=2;startWrapper(); }});
//        iv3.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=3;startWrapper(); }});
//        iv4.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=4;startWrapper(); }});
//        iv5.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=5;startWrapper(); }});
//        iv6.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=6;startWrapper(); }});
//        iv7.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=7;startWrapper(); }});
//        iv8.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=8;startWrapper(); }});
//        iv9.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=9;startWrapper(); }});
//        iv10.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=10;startWrapper(); }});
//        iv11.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=11;startWrapper(); }});
//        iv12.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=12;startWrapper(); }});
//        iv13.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=13;startWrapper(); }});
//        iv14.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=14;startWrapper(); }});
//        iv15.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=15;startWrapper(); }});
//        iv16.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=16;startWrapper(); }});
//        iv17.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=17;startWrapper(); }});
//        iv18.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=18;startWrapper(); }});
//        iv19.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=19;startWrapper(); }});
//        iv20.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=20;startWrapper(); }});
//        iv21.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=21;startWrapper(); }});
//        iv22.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=22;startWrapper(); }});
//        iv23.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=23;startWrapper(); }});
//        iv24.setOnClickListener(new View.OnClickListener() {public void onClick(View view) { Constants.messageID=24;startWrapper(); }});
//
//        iv25.setOnClickListener(new View.OnClickListener() {
//            @Override
//            public void onClick(View view) {
//                Intent intent
//                        = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
//                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
//                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
//                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE,
//                        Locale.getDefault());
//                intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to text");
//
//                try {
//                    startActivityForResult(intent, 1);
//                }
//                catch (Exception e) {
//                    Toast.makeText(MainActivity.this, " " + e.getMessage(),
//                            Toast.LENGTH_SHORT).show();
//                }
//            }
//        });
    }

    // ********************************** End App Long Methods **********************************


    // Sensor related
    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1) {
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> result = data.getStringArrayListExtra(
                        RecognizerIntent.EXTRA_RESULTS);
                String textresult = Objects.requireNonNull(result).get(0);
                int mindist = Integer.MAX_VALUE;
                int minval = 1;
                for (int i = 1; i<=24; i++) {
                    int dist = Utils.LevenshteinDistance(textresult,Constants.mmap.get(i));
                    if (dist<mindist) {
                        mindist=dist;
                        minval=i;
                    }
                }
                Utils.log("voicematch "+mindist+","+minval+","+Constants.mmap.get(minval));
                Constants.messageID=minval;
                startWrapper();
            }
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (Constants.sensorFlag && Constants.imu) {
            if (event.sensor.equals(accelerometer)) {
                Constants.acc.add(event.values[0]+","+event.values[1]+","+event.values[2]+"\n");
            }
            else if (event.sensor.equals(gyroscope)) {
                Constants.gyro.add(event.values[0]+","+event.values[1]+","+event.values[2]+"\n");
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int i) {
    }

}
