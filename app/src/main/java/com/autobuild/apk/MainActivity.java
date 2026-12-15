package com.autobuild.apk;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Filter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ProgressBar;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.core.widget.NestedScrollView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "auto_build_apk_prefs";
    private EditText etSourcePath, etOwner, etBranch, etTag, etToken;
    private TextView etLog;
    private NestedScrollView svLog;
    private AutoCompleteTextView actvRemoteTarget;
    private AutoCompleteTextView actvRepoList;
    private ProgressBar progressBar;
    private Uri pickedFileUri;
    private Uri pickedTreeUri;
    private String pickedFileName = "";
    private boolean treatPickedFileAsZip = false;
    private static final String CHANNEL_ID = "auto_build_apk_bg_channel";
    private static final int NOTIF_ID = 1111;
    private static final int REQ_STORAGE_PERMS = 1001;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock buildWakeLock;
    private volatile int activeBgTasks = 0;

    private final ActivityResultLauncher<Intent> manageStorageLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (Environment.isExternalStorageManager()) {
                        log("Đã cấp quyền truy cập toàn bộ bộ nhớ (MANAGE_EXTERNAL_STORAGE).");
                    } else {
                        log("Lưu ý: Chưa bật 'Cho phép quản lý mọi tệp', app vẫn dùng bộ nhớ riêng/Downloads dự phòng.");
                    }
                }
            });

    private final List<String> remoteTargetOptions = new ArrayList<>();
    private ArrayAdapter<String> remoteTargetAdapter;
    private PopupWindow remoteTargetPopup;
    private boolean isUpdatingTargetList = false;
    private final List<String> repoOptions = new ArrayList<>();
    private final LinkedHashMap<String, String> repoDefaultBranches = new LinkedHashMap<>();
    private ArrayAdapter<String> repoAdapter;
    private PopupWindow repoListPopup;
    private boolean isUpdatingRepoList = false;
    private boolean isAutoFetching = false;
    private String lastAutoFetchedToken = "";
    private Runnable autoFetchRunnable;

    private final ActivityResultLauncher<String[]> filePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {
                    }
                    pickedTreeUri = null;
                    pickedFileUri = uri;
                    pickedFileName = queryDisplayName(uri);
                    treatPickedFileAsZip = pickedFileName.toLowerCase(Locale.ROOT).endsWith(".zip");
                    etSourcePath.setText(uri.toString());
                    log("Đã chọn file: " + pickedFileName + (treatPickedFileAsZip ? " (tự giải nén đẩy cả cây thư mục)" : ""));
                }
            });

    private final ActivityResultLauncher<String[]> zipPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {
                    }
                    pickedTreeUri = null;
                    pickedFileUri = uri;
                    pickedFileName = queryDisplayName(uri);
                    treatPickedFileAsZip = true;
                    etSourcePath.setText(uri.toString());
                    log("Đã nạp gói .ZIP: " + pickedFileName + " (sẽ giải nén đẩy toàn bộ cây thư mục)");
                }
            });

    private final ActivityResultLauncher<Uri> dirPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) {
                    try {
                        getContentResolver().takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        );
                    } catch (Exception ignored) {
                    }
                    pickedFileUri = null;
                    treatPickedFileAsZip = false;
                    pickedTreeUri = uri;
                    pickedFileName = "";
                    etSourcePath.setText(uri.toString());
                    log("Đã chọn thư mục nguồn: " + uri);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            setContentView(R.layout.activity_main);

            etSourcePath = findViewById(R.id.etSourcePath);
            etOwner = findViewById(R.id.etOwner);
            etBranch = findViewById(R.id.etBranch);
            etTag = findViewById(R.id.etTag);
            actvRemoteTarget = findViewById(R.id.actvRemoteTarget);
            actvRepoList = findViewById(R.id.actvRepoList);
            etToken = findViewById(R.id.etToken);
            etLog = findViewById(R.id.etLog);
            svLog = findViewById(R.id.svLog);
            progressBar = findViewById(R.id.progressBar);

            // Chỉ hiển thị owner từ API, không cho nhập tay
            if (etOwner != null) {
                etOwner.setFocusable(false);
                etOwner.setFocusableInTouchMode(false);
                etOwner.setCursorVisible(false);
                etOwner.setKeyListener(null);
            }

            // Gọn hint chỉ để "Tên repo" và "Đích đến"
            if (actvRepoList != null) {
                actvRepoList.setHint("Tên repo");
                updateLabelBeforeView(actvRepoList, "Tên repo");
            }
            if (actvRemoteTarget != null) {
                actvRemoteTarget.setHint("Đích đến");
                updateLabelBeforeView(actvRemoteTarget, "Đích đến");
            }

            svLog.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                } else if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                }
                return false;
            });

            setupRepoAutoComplete();
            findViewById(R.id.btnShowRepoDropdown).setOnClickListener(v -> {
                try {
                    actvRepoList.requestFocus();
                    showCustomRepoListPopup();
                } catch (Throwable ignored) { }
            });
            setupRemoteTargetAutoComplete();
            findViewById(R.id.btnShowTargetDropdown).setOnClickListener(v -> {
                try {
                    actvRemoteTarget.requestFocus();
                    showCustomRemoteTargetPopup();
                } catch (Throwable ignored) { }
            });

            findViewById(R.id.btnPickDir).setOnClickListener(v -> dirPickerLauncher.launch(null));
            findViewById(R.id.btnPickFile).setOnClickListener(v -> filePickerLauncher.launch(new String[]{"*/*"}));
            findViewById(R.id.btnPickZip).setOnClickListener(v -> zipPickerLauncher.launch(new String[]{"application/zip", "*/*"}));

            findViewById(R.id.btnCheckUser).setOnClickListener(v -> runAsync(this::actionCheckUser));
            findViewById(R.id.btnCreateRepo).setOnClickListener(v -> promptCreateRepo());
            findViewById(R.id.btnRepoInfo).setOnClickListener(v -> runAsync(this::actionRepoInfo));
            findViewById(R.id.btnOpenWeb).setOnClickListener(v -> actionOpenWeb());
            findViewById(R.id.btnDownloadRepo).setOnClickListener(v -> runAsync(this::actionDownloadRepoZip));
            findViewById(R.id.btnOverwriteTarget).setOnClickListener(v -> runAsync(() -> actionPushSource(true)));
            findViewById(R.id.btnRunWorkflow).setOnClickListener(v -> runAsync(this::actionRunWorkflow));
            findViewById(R.id.btnStatus).setOnClickListener(v -> runAsync(this::actionStatus));
            findViewById(R.id.btnDownloadArt).setOnClickListener(v -> runAsync(this::actionDownloadLatestArtifact));
            findViewById(R.id.btnCreateRelease).setOnClickListener(v -> runAsync(this::actionCreateRelease));
            findViewById(R.id.btnBuildFromRepo).setOnClickListener(v -> runAsync(this::actionBuildFromRepo));
            findViewById(R.id.btnAllRepos).setOnClickListener(v -> runAsync(this::actionListAllRepos));
            findViewById(R.id.btnFullFlow).setOnClickListener(v -> runAsync(this::actionFullFlow));
            findViewById(R.id.btnClearLog).setOnClickListener(v -> runOnUiThread(() -> etLog.setText("")));

            etToken.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) { }

                @Override
                public void afterTextChanged(Editable s) {
                    scheduleAutoFetchFromToken(s != null ? s.toString().trim() : "", false);
                }
            });

            createBackgroundNotificationChannel();
            loadPrefs();
            log("Auto Build APK v11.14 sẵn sàng.");
            String initialToken = etToken.getText().toString().trim();
            if (initialToken.length() >= 10) {
                scheduleAutoFetchFromToken(initialToken, true);
            }
        } catch (Throwable t) {
            if (etLog != null) {
                etLog.append("[STARTUP ERROR] " + android.util.Log.getStackTraceString(t) + "\n");
            }
        }
    }

    private void updateLabelBeforeView(View targetView, String shortLabel) {
        try {
            View cur = targetView;
            while (cur != null && cur.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) cur.getParent();
                int idx = parent.indexOfChild(cur);
                if (idx > 0) {
                    View prev = parent.getChildAt(idx - 1);
                    if (prev instanceof TextView && !(prev instanceof EditText)) {
                        ((TextView) prev).setText(shortLabel);
                        return;
                    }
                }
                cur = parent;
            }
        } catch (Throwable ignored) {
        }
    }

    private String cleanItemText(String raw) {
        if (raw == null) return "";
        return raw.replace("\r", "").replace("\n", "").trim();
    }

    private String getRepoInput() {
        String raw = actvRepoList != null ? cleanItemText(actvRepoList.getText().toString()) : "";
        if (raw.contains("/")) {
            String[] parts = raw.split("/", 2);
            return parts[1].trim();
        }
        return raw;
    }

    private void setRepoInput(String repoName) {
        if (actvRepoList == null) return;
        String rp = cleanItemText(repoName);
        if (rp.contains("/")) {
            String[] parts = rp.split("/", 2);
            rp = parts[1].trim();
        }
        isUpdatingRepoList = true;
        try {
            if (!actvRepoList.getText().toString().equals(rp)) {
                actvRepoList.setText(rp, false);
            }
        } finally {
            isUpdatingRepoList = false;
        }
    }

    private String getRemoteTargetInput() {
        return actvRemoteTarget != null ? cleanItemText(actvRemoteTarget.getText().toString()) : "";
    }

    private void setRemoteTargetInput(String target) {
        if (actvRemoteTarget == null) return;
        String clean = cleanItemText(target);
        isUpdatingTargetList = true;
        try {
            if (!actvRemoteTarget.getText().toString().equals(clean)) {
                actvRemoteTarget.setText(clean, false);
            }
        } finally {
            isUpdatingTargetList = false;
        }
    }

    private void applySelectedRepoEntry(String selectedEntry) {
        String clean = cleanItemText(selectedEntry);
        if (clean.isEmpty()) return;
        String ow = etOwner.getText().toString().trim();
        String rp = clean;
        if (clean.contains("/")) {
            String[] parts = clean.split("/", 2);
            ow = parts[0].trim();
            rp = parts[1].trim();
            if (!ow.isEmpty()) {
                etOwner.setText(ow);
            }
        }
        setRepoInput(rp);
        String fullKey = (!ow.isEmpty() ? (ow + "/" + rp) : rp);
        String defBr = repoDefaultBranches.get(fullKey);
        if (defBr == null || defBr.isEmpty()) {
            defBr = repoDefaultBranches.get(rp);
        }
        if (defBr == null || defBr.isEmpty()) {
            for (String key : repoDefaultBranches.keySet()) {
                if (key.equals(rp) || key.endsWith("/" + rp)) {
                    defBr = repoDefaultBranches.get(key);
                    break;
                }
            }
        }
        if (defBr != null && !defBr.isEmpty()) {
            etBranch.setText(defBr);
        }
        savePrefs();
        final String tok = etToken.getText().toString().trim();
        final String finalOw = ow.isEmpty() ? etOwner.getText().toString().trim() : ow;
        final String finalBr = (defBr != null && !defBr.isEmpty()) ? defBr : etBranch.getText().toString().trim();
        final String finalRp = rp;
        if (tok.length() >= 10 && !finalOw.isEmpty() && !finalRp.isEmpty()) {
            executor.execute(() -> updateRemoteTargetOptions(scanRepoPaths(tok, finalOw, finalRp, finalBr), "/"));
        }
    }

    private class SafeDropdownAdapter extends ArrayAdapter<String> {
        private final List<String> allItems = new ArrayList<>();
        private final List<String> visibleItems;
        private final boolean enableHorizontalScroll;

        SafeDropdownAdapter(Context ctx, List<String> backingList, boolean enableHorizontalScroll) {
            super(ctx, android.R.layout.simple_dropdown_item_1line, backingList);
            this.visibleItems = backingList;
            this.enableHorizontalScroll = enableHorizontalScroll;
        }

        void replaceItems(List<String> items) {
            synchronized (allItems) {
                allItems.clear();
                if (items != null) {
                    for (String it : items) {
                        String cleaned = cleanItemText(it);
                        if (!cleaned.isEmpty()) {
                            allItems.add(cleaned);
                        }
                    }
                }
            }
            visibleItems.clear();
            synchronized (allItems) {
                visibleItems.addAll(allItems);
            }
            notifyDataSetChanged();
        }

        @Override
        public Filter getFilter() {
            return new Filter() {
                @Override
                protected FilterResults performFiltering(CharSequence constraint) {
                    FilterResults results = new FilterResults();
                    synchronized (allItems) {
                        if (constraint == null || constraint.toString().trim().isEmpty()) {
                            List<String> copy = new ArrayList<>(allItems);
                            results.values = copy;
                            results.count = copy.size();
                        } else {
                            String q = constraint.toString().trim().toLowerCase(Locale.ROOT);
                            List<String> filtered = new ArrayList<>();
                            for (String item : allItems) {
                                if (item.toLowerCase(Locale.ROOT).contains(q)) {
                                    filtered.add(item);
                                }
                            }
                            results.values = filtered;
                            results.count = filtered.size();
                        }
                    }
                    return results;
                }

                @Override
                @SuppressWarnings("unchecked")
                protected void publishResults(CharSequence constraint, FilterResults results) {
                    visibleItems.clear();
                    if (results != null && results.values != null) {
                        visibleItems.addAll((List<String>) results.values);
                    }
                    notifyDataSetChanged();
                }
            };
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = super.getView(position, convertView, parent);
            if (view instanceof TextView) {
                TextView tv = (TextView) view;
                tv.setTextColor(Color.parseColor("#F8FAFC"));
                tv.setBackgroundColor(Color.parseColor("#1E293B"));
                tv.setTextSize(12f);
                tv.setSingleLine(true);
            }
            return view;
        }

        @Override
        public View getDropDownView(int position, View convertView, ViewGroup parent) {
            String itemText = "";
            if (position >= 0 && position < visibleItems.size()) {
                itemText = cleanItemText(visibleItems.get(position));
            }
            if (enableHorizontalScroll) {
                HorizontalScrollView hsv;
                TextView tv;
                if (convertView instanceof HorizontalScrollView && ((HorizontalScrollView) convertView).getChildCount() > 0
                        && ((HorizontalScrollView) convertView).getChildAt(0) instanceof TextView) {
                    hsv = (HorizontalScrollView) convertView;
                    tv = (TextView) hsv.getChildAt(0);
                } else {
                    hsv = new HorizontalScrollView(getContext());
                    hsv.setHorizontalScrollBarEnabled(true);
                    hsv.setScrollbarFadingEnabled(false);
                    hsv.setFillViewport(false);
                    hsv.setBackgroundColor(Color.parseColor("#0F172A"));
                    hsv.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    tv = new TextView(getContext());
                    hsv.addView(tv, new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                    ));
                }
                tv.setText(itemText);
                tv.setPadding(20, 14, 48, 14);
                tv.setMinHeight(0);
                tv.setMinimumHeight(0);
                tv.setTextColor(Color.parseColor("#F8FAFC"));
                tv.setBackgroundColor(Color.parseColor("#0F172A"));
                tv.setTextSize(12f);
                tv.setSingleLine(true);
                tv.setMaxLines(1);
                tv.setEllipsize(null);
                tv.setHorizontallyScrolling(true);
                tv.measure(
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                );
                int measuredW = Math.max(tv.getMeasuredWidth(), 2000);
                tv.setLayoutParams(new HorizontalScrollView.LayoutParams(
                        measuredW,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                ));
                hsv.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                ));
                hsv.scrollTo(0, 0);
                final int pos = position;
                final float[] dragState = new float[3]; // [0]=lastX, [1]=startX, [2]=movedFlag
                View.OnTouchListener horizontalDragListener = (v, ev) -> {
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        dragState[0] = ev.getRawX();
                        dragState[1] = ev.getRawX();
                        dragState[2] = 0f;
                        hsv.requestDisallowInterceptTouchEvent(true);
                        if (hsv.getParent() != null) {
                            hsv.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (parent != null) {
                            parent.requestDisallowInterceptTouchEvent(true);
                        }
                        return false;
                    } else if (action == MotionEvent.ACTION_MOVE) {
                        float rawX = ev.getRawX();
                        float dx = dragState[0] - rawX;
                        if (Math.abs(rawX - dragState[1]) > 8f) {
                            dragState[2] = 1f;
                        }
                        if (dragState[2] > 0.5f) {
                            int targetX = Math.max(0, hsv.getScrollX() + Math.round(dx));
                            hsv.scrollTo(targetX, 0);
                            hsv.requestDisallowInterceptTouchEvent(true);
                            if (hsv.getParent() != null) {
                                hsv.getParent().requestDisallowInterceptTouchEvent(true);
                            }
                            if (parent != null) {
                                parent.requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        dragState[0] = rawX;
                        return dragState[2] > 0.5f;
                    } else if (action == MotionEvent.ACTION_UP) {
                        boolean wasDragging = dragState[2] > 0.5f;
                        dragState[2] = 0f;
                        if (hsv.getParent() != null) {
                            hsv.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (parent != null) {
                            parent.requestDisallowInterceptTouchEvent(false);
                        }
                        if (wasDragging) {
                            return true;
                        }
                        if (parent instanceof AdapterView) {
                            ((AdapterView<?>) parent).performItemClick(hsv, pos, getItemId(pos));
                        }
                        return true;
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        dragState[2] = 0f;
                        if (hsv.getParent() != null) {
                            hsv.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (parent != null) {
                            parent.requestDisallowInterceptTouchEvent(false);
                        }
                        return false;
                    }
                    return false;
                };
                hsv.setOnTouchListener(horizontalDragListener);
                tv.setOnTouchListener(horizontalDragListener);
                return hsv;
            }

            View view = super.getDropDownView(position, convertView, parent);
            if (view instanceof TextView) {
                TextView tv = (TextView) view;
                tv.setText(itemText);
                tv.setPadding(20, 12, 20, 12);
                tv.setMinHeight(0);
                tv.setMinimumHeight(0);
                tv.setTextColor(Color.parseColor("#F8FAFC"));
                tv.setBackgroundColor(Color.parseColor("#0F172A"));
                tv.setTextSize(12f);
                tv.setSingleLine(true);
                tv.setMaxLines(1);
            }
            return view;
        }
    }

    private void setupRepoAutoComplete() {
        repoOptions.clear();
        repoAdapter = new SafeDropdownAdapter(this, repoOptions, false);
        actvRepoList.setAdapter(null);
        actvRepoList.setDropDownHeight(0);
        actvRepoList.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (isUpdatingRepoList) return;
                String raw = s != null ? cleanItemText(s.toString()) : "";
                if (raw.contains("/")) {
                    String[] parts = raw.split("/", 2);
                    if (!parts[0].trim().isEmpty() && etOwner.getText().toString().trim().isEmpty()) {
                        etOwner.setText(parts[0].trim());
                    }
                    setRepoInput(parts[1].trim());
                }
            }
        });
    }

    private void showCustomRepoListPopup() {
        if (repoListPopup != null && repoListPopup.isShowing()) {
            repoListPopup.dismiss();
            return;
        }
        List<String> items = new ArrayList<>();
        for (String opt : repoOptions) {
            String c = cleanItemText(opt);
            if (!c.isEmpty() && !items.contains(c)) {
                items.add(c);
            }
        }
        if (items.isEmpty()) {
            String cur = getRepoInput();
            if (!cur.isEmpty()) items.add(cur);
        }
        if (items.isEmpty()) {
            return;
        }

        View anchor = (actvRepoList.getParent() instanceof View)
                ? (View) actvRepoList.getParent()
                : actvRepoList;
        int anchorWidth = anchor.getWidth();
        if (anchorWidth <= 0) {
            anchorWidth = getResources().getDisplayMetrics().widthPixels - 48;
        }

        ScrollView verticalScroll = new ScrollView(this);
        verticalScroll.setFillViewport(true);
        verticalScroll.setVerticalScrollBarEnabled(true);

        HorizontalScrollView horizontalScroll = new HorizontalScrollView(this);
        horizontalScroll.setHorizontalScrollBarEnabled(true);
        horizontalScroll.setScrollbarFadingEnabled(false);
        horizontalScroll.setFillViewport(true);

        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setBackgroundColor(Color.parseColor("#0F172A"));

        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(12 * density);
        int padV = Math.round(10 * density);
        int maxTextWidth = anchorWidth;

        List<TextView> rowViews = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            final String itemText = items.get(i);
            TextView tv = new TextView(this);
            tv.setText(itemText);
            tv.setTextColor(Color.parseColor("#F8FAFC"));
            tv.setTextSize(12.5f);
            tv.setSingleLine(true);
            tv.setMaxLines(1);
            tv.setEllipsize(null);
            tv.setPadding(padH, padV, padH + Math.round(24 * density), padV);
            tv.setBackgroundColor(i % 2 == 0 ? Color.parseColor("#0F172A") : Color.parseColor("#162033"));
            tv.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            );
            if (tv.getMeasuredWidth() > maxTextWidth) {
                maxTextWidth = tv.getMeasuredWidth();
            }
            tv.setOnClickListener(v -> {
                if (repoListPopup != null && repoListPopup.isShowing()) {
                    repoListPopup.dismiss();
                }
                applySelectedRepoEntry(itemText);
            });
            rowViews.add(tv);
        }

        for (TextView tv : rowViews) {
            listContainer.addView(tv, new LinearLayout.LayoutParams(
                    maxTextWidth,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
        }

        horizontalScroll.addView(listContainer, new ViewGroup.LayoutParams(
                maxTextWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        verticalScroll.addView(horizontalScroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        int maxPopupHeight = Math.round(260 * density);
        int rowHeight = Math.round(38 * density);
        int popupHeight = Math.min(maxPopupHeight, Math.max(rowHeight, items.size() * rowHeight + Math.round(12 * density)));

        PopupWindow popup = new PopupWindow(verticalScroll, anchorWidth, popupHeight, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.parseColor("#0F172A")));
        popup.setOutsideTouchable(true);
        popup.setElevation(12 * density);
        repoListPopup = popup;
        popup.showAsDropDown(anchor, 0, Math.round(4 * density));
    }

    private void updateRepoListOptions(List<JSONObject> repos) {
        runOnUiThread(() -> {
            isUpdatingRepoList = true;
            try {
                LinkedHashMap<String, Boolean> unique = new LinkedHashMap<>();
                String curRepo = getRepoInput();
                if (!curRepo.isEmpty()) {
                    unique.put(curRepo, true);
                }
                if (repos != null) {
                    for (JSONObject r : repos) {
                        String fullName = cleanItemText(r.optString("full_name", ""));
                        String repoName = cleanItemText(r.optString("name", ""));
                        if (repoName.isEmpty() && fullName.contains("/")) {
                            repoName = fullName.split("/", 2)[1].trim();
                        }
                        String defBr = cleanItemText(r.optString("default_branch", "main"));
                        String branchVal = defBr.isEmpty() ? "main" : defBr;
                        if (!repoName.isEmpty()) {
                            unique.put(repoName, true);
                            repoDefaultBranches.put(repoName, branchVal);
                        }
                        if (!fullName.isEmpty()) {
                            repoDefaultBranches.put(fullName, branchVal);
                        }
                    }
                }
                List<String> repoNameList = new ArrayList<>(unique.keySet());
                if (repoAdapter instanceof SafeDropdownAdapter) {
                    ((SafeDropdownAdapter) repoAdapter).replaceItems(repoNameList);
                }
                if (!curRepo.isEmpty() && actvRepoList.getText().toString().trim().isEmpty()) {
                    actvRepoList.setText(curRepo, false);
                }
            } finally {
                isUpdatingRepoList = false;
            }
        });
    }

    private void applySelectedTargetEntry(String selected) {
        if (selected == null) return;
        String clean = cleanItemText(selected);
        setRemoteTargetInput(clean);
        applyTargetToInputs(parseTarget(clean));
    }

    private void setupRemoteTargetAutoComplete() {
        remoteTargetOptions.clear();
        remoteTargetOptions.add("/");
        remoteTargetAdapter = new SafeDropdownAdapter(this, remoteTargetOptions, false);
        actvRemoteTarget.setAdapter(null);
        actvRemoteTarget.setDropDownHeight(0);
    }

    private void showCustomRemoteTargetPopup() {
        if (remoteTargetPopup != null && remoteTargetPopup.isShowing()) {
            remoteTargetPopup.dismiss();
            return;
        }
        List<String> items = new ArrayList<>();
        for (String opt : remoteTargetOptions) {
            String c = cleanItemText(opt);
            if (!c.isEmpty() && !items.contains(c)) {
                items.add(c);
            }
        }
        if (items.isEmpty()) {
            items.add("/");
        }

        View anchor = (actvRemoteTarget.getParent() instanceof View)
                ? (View) actvRemoteTarget.getParent()
                : actvRemoteTarget;
        int anchorWidth = anchor.getWidth();
        if (anchorWidth <= 0) {
            anchorWidth = getResources().getDisplayMetrics().widthPixels - 48;
        }

        ScrollView verticalScroll = new ScrollView(this);
        verticalScroll.setFillViewport(true);
        verticalScroll.setVerticalScrollBarEnabled(true);

        HorizontalScrollView horizontalScroll = new HorizontalScrollView(this);
        horizontalScroll.setHorizontalScrollBarEnabled(true);
        horizontalScroll.setScrollbarFadingEnabled(false);
        horizontalScroll.setFillViewport(true);

        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setBackgroundColor(Color.parseColor("#0F172A"));

        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(12 * density);
        int padV = Math.round(10 * density);
        int maxTextWidth = anchorWidth;

        List<TextView> rowViews = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            final String itemText = items.get(i);
            TextView tv = new TextView(this);
            tv.setText(itemText);
            tv.setTextColor(Color.parseColor("#F8FAFC"));
            tv.setTextSize(12.5f);
            tv.setSingleLine(true);
            tv.setMaxLines(1);
            tv.setEllipsize(null);
            tv.setPadding(padH, padV, padH + Math.round(24 * density), padV);
            tv.setBackgroundColor(i % 2 == 0 ? Color.parseColor("#0F172A") : Color.parseColor("#162033"));
            tv.measure(
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            );
            if (tv.getMeasuredWidth() > maxTextWidth) {
                maxTextWidth = tv.getMeasuredWidth();
            }
            tv.setOnClickListener(v -> {
                if (remoteTargetPopup != null && remoteTargetPopup.isShowing()) {
                    remoteTargetPopup.dismiss();
                }
                applySelectedTargetEntry(itemText);
            });
            rowViews.add(tv);
        }

        for (TextView tv : rowViews) {
            listContainer.addView(tv, new LinearLayout.LayoutParams(
                    maxTextWidth,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
        }

        horizontalScroll.addView(listContainer, new ViewGroup.LayoutParams(
                maxTextWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        verticalScroll.addView(horizontalScroll, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        int maxPopupHeight = Math.round(260 * density);
        int rowHeight = Math.round(38 * density);
        int popupHeight = Math.min(maxPopupHeight, Math.max(rowHeight, items.size() * rowHeight + Math.round(12 * density)));

        PopupWindow popup = new PopupWindow(verticalScroll, anchorWidth, popupHeight, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.parseColor("#0F172A")));
        popup.setOutsideTouchable(true);
        popup.setElevation(12 * density);
        remoteTargetPopup = popup;
        popup.showAsDropDown(anchor, 0, Math.round(4 * density));
    }

    private void updateRemoteTargetOptions(List<String> newPaths, String selectPath) {
        runOnUiThread(() -> {
            isUpdatingTargetList = true;
            try {
                LinkedHashMap<String, Boolean> unique = new LinkedHashMap<>();
                unique.put("/", true);
                String currentBox = getRemoteTargetInput();
                if (!currentBox.isEmpty()) {
                    unique.put(currentBox, true);
                }
                if (newPaths != null) {
                    for (String p : newPaths) {
                        String cleaned = cleanItemText(p);
                        if (!cleaned.isEmpty()) {
                            unique.put(cleaned, true);
                        }
                    }
                }
                List<String> fullList = new ArrayList<>(unique.keySet());
                if (remoteTargetAdapter instanceof SafeDropdownAdapter) {
                    ((SafeDropdownAdapter) remoteTargetAdapter).replaceItems(fullList);
                }

                String desired = (selectPath != null && !cleanItemText(selectPath).isEmpty()) ? cleanItemText(selectPath) : currentBox;
                if (!desired.isEmpty() && actvRemoteTarget.getText().toString().trim().isEmpty()) {
                    actvRemoteTarget.setText(desired, false);
                }
            } finally {
                isUpdatingTargetList = false;
            }
        });
    }

    private List<JSONObject> fetchAllRepos(String token) throws Exception {
        List<JSONObject> all = new ArrayList<>();
        int page = 1;
        while (true) {
            String resp = apiRequest("GET", "https://api.github.com/user/repos?per_page=100&sort=updated&page=" + page, token, null);
            JSONArray arr = new JSONArray(resp);
            if (arr.length() == 0) break;
            for (int i = 0; i < arr.length(); i++) {
                all.add(arr.getJSONObject(i));
            }
            if (arr.length() < 100) break;
            page++;
        }
        return all;
    }

    private List<String> scanRepoPaths(String token, String owner, String repo, String branch) {
        List<String> result = new ArrayList<>();
        result.add("/");
        try {
            String targetBranch = resolveTargetBranch(token, owner, repo, branch);
            String refStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/ref/heads/" + URLEncoder.encode(targetBranch, "UTF-8"), token, null);
            String commitSha = new JSONObject(refStr).getJSONObject("object").getString("sha");
            String commitStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits/" + commitSha, token, null);
            String treeSha = new JSONObject(commitStr).getJSONObject("tree").getString("sha");
            String treeStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees/" + treeSha + "?recursive=1", token, null);
            JSONArray entries = new JSONObject(treeStr).optJSONArray("tree");
            if (entries != null) {
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject item = entries.getJSONObject(i);
                    String type = item.optString("type", "");
                    String path = cleanItemText(item.optString("path", ""));
                    if (path.isEmpty()) continue;
                    if ("tree".equals(type)) {
                        result.add("/" + path + "/");
                    } else if ("blob".equals(type)) {
                        result.add("/" + path);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private void scheduleAutoFetchFromToken(String token, boolean force) {
        if (autoFetchRunnable != null) {
            mainHandler.removeCallbacks(autoFetchRunnable);
        }
        if (token == null || token.trim().length() < 10) return;
        final String cleanToken = token.trim();
        autoFetchRunnable = () -> executor.execute(() -> {
            if (isAutoFetching) return;
            if (!force && cleanToken.equals(lastAutoFetchedToken)) return;
            isAutoFetching = true;
            try {
                JSONObject user = new JSONObject(apiRequest("GET", "https://api.github.com/user", cleanToken, null));
                final String login = user.optString("login", "").trim();
                if (login.isEmpty()) return;

                lastAutoFetchedToken = cleanToken;
                runOnUiThread(() -> etOwner.setText(login));

                List<JSONObject> allRepos = fetchAllRepos(cleanToken);
                updateRepoListOptions(allRepos);
                String ownerVal = login;
                String repoVal = getRepoInput();
                String branchVal = etBranch.getText().toString().trim();

                if (repoVal.isEmpty() && !allRepos.isEmpty()) {
                    JSONObject first = allRepos.get(0);
                    String fullName = first.optString("full_name", "");
                    String[] parts = fullName.split("/");
                    if (parts.length == 2) {
                        ownerVal = parts[0];
                        repoVal = parts[1];
                        if (branchVal.isEmpty()) {
                            branchVal = first.optString("default_branch", "main");
                        }
                        final String fOwner = ownerVal;
                        final String fRepo = repoVal;
                        final String fBranch = branchVal;
                        runOnUiThread(() -> {
                            etOwner.setText(fOwner);
                            setRepoInput(fRepo);
                            etBranch.setText(fBranch);
                        });
                    }
                }

                List<String> paths = new ArrayList<>();
                paths.add("/");
                if (!ownerVal.isEmpty() && !repoVal.isEmpty()) {
                    paths = scanRepoPaths(cleanToken, ownerVal, repoVal, branchVal);
                }
                updateRemoteTargetOptions(paths, null);
                savePrefs();
                log("Tự động lấy thông tin Token (" + login + "): " + allRepos.size() + " repo.");
            } catch (Exception ignored) {
            } finally {
                isAutoFetching = false;
            }
        });
        mainHandler.postDelayed(autoFetchRunnable, 600);
    }

    private String sanitizeNamePart(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "app";
        String cleaned = raw.trim().replaceAll("[\\/:*?\"<>|\\s]+", "_").replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "app" : cleaned;
    }

    private String currentTag() {
        String raw = etTag.getText().toString().trim();
        return raw.isEmpty() ? "v1.0.0" : raw;
    }

    private String buildContextLink(Long runId) {
        String owner = etOwner.getText().toString().trim();
        String repo = getRepoInput();
        if (!owner.isEmpty() && !repo.isEmpty()) {
            if (runId != null && runId > 0) {
                return "https://github.com/" + owner + "/" + repo + "/actions/runs/" + runId;
            }
            return "https://github.com/" + owner + "/" + repo;
        }
        if (!owner.isEmpty()) {
            return "https://github.com/" + owner;
        }
        return "https://github.com";
    }

    private void logError(String msg, Long runId) {
        String detail = (msg == null || msg.trim().isEmpty()) ? "Lỗi không xác định" : msg.trim();
        if (detail.contains("http://") || detail.contains("https://")) {
            log("LỖI: " + detail);
        } else {
            log("LỖI: " + detail + " | Link: " + buildContextLink(runId));
        }
    }

    private String queryDisplayName(Uri uri) {
        String name = "file.bin";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String val = cursor.getString(idx);
                    if (val != null && !val.trim().isEmpty()) {
                        name = val.trim();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private void loadPrefs() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        etSourcePath.setText(prefs.getString("source", ""));
        etOwner.setText(prefs.getString("owner", ""));
        setRepoInput(prefs.getString("repo", ""));
        String br = prefs.getString("branch", "main");
        etBranch.setText(br == null || br.trim().isEmpty() ? "main" : br.trim());
        String tg = prefs.getString("tag", "v1.0.0");
        etTag.setText(tg == null || tg.trim().isEmpty() ? "v1.0.0" : tg.trim());
        String savedTarget = cleanItemText(prefs.getString("remote_target", ""));
        setRemoteTargetInput(savedTarget);
        etToken.setText(prefs.getString("token", ""));

        List<String> cached = new ArrayList<>();
        String rawHist = prefs.getString("remote_target_history", "");
        if (rawHist != null && !rawHist.trim().isEmpty()) {
            for (String line : rawHist.split("\n")) {
                String cleaned = cleanItemText(line);
                if (!cleaned.isEmpty()) {
                    cached.add(cleaned);
                }
            }
        }
        updateRemoteTargetOptions(cached, savedTarget);
    }

    private void savePrefs() {
        String br = etBranch.getText().toString().trim();
        String tg = etTag.getText().toString().trim();
        String curTarget = getRemoteTargetInput();

        LinkedHashMap<String, Boolean> hist = new LinkedHashMap<>();
        if (!curTarget.isEmpty()) hist.put(curTarget, true);
        for (String opt : remoteTargetOptions) {
            String cleaned = cleanItemText(opt);
            if (!cleaned.isEmpty() && !"/".equals(cleaned)) {
                hist.put(cleaned, true);
            }
        }
        StringBuilder sb = new StringBuilder();
        int cnt = 0;
        for (String key : hist.keySet()) {
            if (cnt++ >= 30) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(key);
        }

        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("source", etSourcePath.getText().toString().trim())
                .putString("owner", etOwner.getText().toString().trim())
                .putString("repo", getRepoInput())
                .putString("branch", br.isEmpty() ? "main" : br)
                .putString("tag", tg.isEmpty() ? "v1.0.0" : tg)
                .putString("remote_target", curTarget)
                .putString("remote_target_history", sb.toString())
                .putString("token", etToken.getText().toString().trim())
                .apply();
    }

    private void log(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        runOnUiThread(() -> {
            etLog.append("[" + ts + "] " + msg + "\n");
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void setBusy(boolean busy) {
        runOnUiThread(() -> {
            progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);
            setButtonsEnabled(findViewById(android.R.id.content), !busy);
        });
    }

    private void setButtonsEnabled(View view, boolean enabled) {
        if (view instanceof android.widget.Button && view.getId() != R.id.btnClearLog) {
            view.setEnabled(enabled);
        } else if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                setButtonsEnabled(vg.getChildAt(i), enabled);
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingAction {
        void run() throws Exception;
    }

    private void createBackgroundNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "Auto Build APK Background",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Duy trì tiến trình đồng bộ GitHub và tải APK khi chạy nền");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void acquireWakeLockAndService(String statusText) {
        try {
            if (buildWakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    buildWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoBuildAPK:BackgroundWork");
                    buildWakeLock.setReferenceCounted(false);
                }
            }
            if (buildWakeLock != null && !buildWakeLock.isHeld()) {
                buildWakeLock.acquire(30 * 60 * 1000L);
            }
        } catch (Exception ignored) {
        }
        try {
            Intent svc = new Intent(this, BackgroundKeepAliveService.class);
            svc.putExtra("status_text", statusText);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLockAndService() {
        try {
            if (buildWakeLock != null && buildWakeLock.isHeld()) {
                buildWakeLock.release();
            }
        } catch (Exception ignored) {
        }
        try {
            stopService(new Intent(this, BackgroundKeepAliveService.class));
        } catch (Exception ignored) {
        }
    }

    private void runAsync(ThrowingAction action) {
        savePrefs();
        activeBgTasks++;
        acquireWakeLockAndService("Đang xử lý tác vụ GitHub / APK...");
        setBusy(true);
        executor.execute(() -> {
            try {
                action.run();
            } catch (Exception ex) {
                logError(ex.getMessage(), null);
            } finally {
                activeBgTasks = Math.max(0, activeBgTasks - 1);
                if (activeBgTasks == 0) {
                    releaseWakeLockAndService();
                }
                setBusy(false);
            }
        });
    }

    private static class TargetInfo {
        String owner = "";
        String repo = "";
        String branch = "";
        String path = "";
        boolean isFile = false;
        boolean isDirectory = false;
    }

    private static class SourceEntry {
        final String relPath;
        final byte[] bytes;

        SourceEntry(String relPath, byte[] bytes) {
            this.relPath = relPath;
            this.bytes = bytes;
        }
    }

    private String normalizeRemotePath(String raw) {
        if (raw == null) return "";
        return cleanItemText(raw).replace("\\", "/").replaceAll("^/+|/+$", "");
    }

    private TargetInfo parseTarget(String raw) {
        TargetInfo info = new TargetInfo();
        if (raw == null) return info;
        String t = cleanItemText(raw);
        if (t.isEmpty()) return info;

        if (t.startsWith("http://") || t.startsWith("https://")) {
            try {
                Uri uri = Uri.parse(t);
                String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
                String cleanPath = uri.getPath() != null ? uri.getPath().replaceAll("^/+|/+$", "") : "";
                String[] segs = cleanPath.isEmpty() ? new String[0] : cleanPath.split("/");

                if ("raw.githubusercontent.com".equals(host) && segs.length >= 4) {
                    info.owner = segs[0];
                    info.repo = segs[1];
                    info.branch = segs[2];
                    info.path = joinRange(segs, 3);
                    info.isFile = true;
                    return info;
                }

                if (host.endsWith("github.com") && segs.length >= 2) {
                    info.owner = segs[0];
                    info.repo = segs[1].endsWith(".git") ? segs[1].substring(0, segs[1].length() - 4) : segs[1];
                    if (segs.length >= 4) {
                        String mode = segs[2].toLowerCase(Locale.ROOT);
                        info.branch = segs[3];
                        if (segs.length > 4) {
                            info.path = joinRange(segs, 4);
                        }
                        info.isFile = "blob".equals(mode) || "edit".equals(mode) || "raw".equals(mode);
                        info.isDirectory = "tree".equals(mode);
                    }
                    return info;
                }
            } catch (Exception ignored) {
            }
        }

        info.path = normalizeRemotePath(t);
        info.isDirectory = t.endsWith("/") || t.endsWith("\\");
        return info;
    }

    private String joinRange(String[] segs, int startIdx) {
        StringBuilder sb = new StringBuilder();
        for (int i = startIdx; i < segs.length; i++) {
            if (i > startIdx) sb.append("/");
            sb.append(segs[i]);
        }
        return sb.toString();
    }

    private void applyTargetToInputs(TargetInfo info) {
        runOnUiThread(() -> {
            if (!info.owner.isEmpty()) etOwner.setText(info.owner);
            if (!info.repo.isEmpty()) setRepoInput(info.repo);
            if (!info.branch.isEmpty()) etBranch.setText(info.branch);
        });
    }

    private String requireToken() throws Exception {
        String token = etToken.getText().toString().trim();
        if (token.isEmpty()) throw new Exception("Vui lòng nhập GitHub Personal Access Token (PAT)!");
        return token;
    }

    private String[] requireOwnerRepo(String token) throws Exception {
        String owner = etOwner.getText().toString().trim();
        if (owner.isEmpty()) {
            JSONObject user = new JSONObject(apiRequest("GET", "https://api.github.com/user", token, null));
            owner = user.optString("login", "").trim();
            if (!owner.isEmpty()) {
                final String fetchedOwner = owner;
                runOnUiThread(() -> etOwner.setText(fetchedOwner));
            }
        }
        String repo = getRepoInput();
        if (owner.isEmpty() || repo.isEmpty()) {
            throw new Exception("Vui lòng kiểm tra Token và nhập Tên repo!");
        }
        return new String[]{owner, repo};
    }

    private String resolveTargetBranch(String token, String owner, String repo, String inputBranch) throws Exception {
        String trimmed = inputBranch == null ? "" : inputBranch.trim();
        if (!trimmed.isEmpty()) return trimmed;
        String repoStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo, token, null);
        JSONObject repoObj = new JSONObject(repoStr);
        String defBranch = repoObj.optString("default_branch", "main");
        return defBranch.isEmpty() ? "main" : defBranch;
    }

    private String apiRequest(String method, String urlStr, String token, String jsonBody) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "AutoApkBuilder/2.0");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);

        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }

        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readAllText(stream);
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("Lỗi API (" + code + "): " + resp);
        }
        return resp;
    }

    private byte[] uploadBinaryRequest(String method, String urlStr, String token, String contentType, byte[] data) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "AutoApkBuilder/2.0");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("Content-Type", contentType);
        conn.setRequestProperty("Content-Length", String.valueOf(data.length));
        conn.setFixedLengthStreamingMode(data.length);
        conn.setDoOutput(true);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(120000);

        try (OutputStream os = conn.getOutputStream()) {
            os.write(data);
            os.flush();
        }

        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        byte[] respBytes = readAllStreamBytes(stream);
        conn.disconnect();
        if (code < 200 || code >= 300) {
            String err = new String(respBytes, StandardCharsets.UTF_8).trim();
            throw new Exception("Lỗi Upload (" + code + "): " + err);
        }
        return respBytes;
    }

    private byte[] downloadBytes(String urlStr, String token) throws Exception {
        String currentUrl = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "AutoApkBuilder/2.0");
            boolean isGithubHost = "api.github.com".equalsIgnoreCase(url.getHost())
                    || "github.com".equalsIgnoreCase(url.getHost())
                    || url.getHost().toLowerCase(Locale.ROOT).endsWith(".github.com");
            if (isGithubHost && token != null && !token.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token.trim());
                conn.setRequestProperty("Accept", "application/vnd.github+json");
            }
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(25000);
            conn.setReadTimeout(90000);

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new Exception("Tải thất bại (" + code + "): thiếu Location redirect từ " + currentUrl);
                }
                currentUrl = new URL(url, loc.trim()).toString();
                continue;
            }

            InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (code < 200 || code >= 300) {
                String err = readAllText(stream);
                conn.disconnect();
                throw new Exception("Tải thất bại (" + code + ") tại " + currentUrl + ": " + err);
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            if (stream != null) stream.close();
            conn.disconnect();
            byte[] result = baos.toByteArray();
            if (result.length == 0) {
                throw new Exception("Tải thất bại: dữ liệu trả về rỗng từ " + currentUrl);
            }
            return result;
        }
        throw new Exception("Tải thất bại: chuyển hướng quá nhiều lần từ " + urlStr);
    }

    private String readAllText(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append("\n");
            }
        }
        return sb.toString().trim();
    }

    private byte[] readAllStreamBytes(InputStream is) throws Exception {
        if (is == null) return new byte[0];
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private boolean isIgnoredPath(String relPath) {
        String norm = "/" + relPath.replace("\\", "/") + "/";
        String[] ignored = {"/.git/", "/build/", "/.gradle/", "/.idea/", "/APK_Output/", "/bin/", "/obj/"};
        for (String ig : ignored) {
            if (norm.contains(ig)) return true;
        }
        return false;
    }

    private void collectLocalDirEntries(File dir, String prefix, List<SourceEntry> out) throws Exception {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName();
            String rel = prefix.isEmpty() ? name : (prefix + "/" + name);
            if (isIgnoredPath(rel)) continue;
            if (child.isDirectory()) {
                collectLocalDirEntries(child, rel, out);
            } else if (child.isFile()) {
                try (FileInputStream fis = new FileInputStream(child)) {
                    out.add(new SourceEntry(rel, readAllStreamBytes(fis)));
                }
            }
        }
    }

    private void collectDocumentTreeEntries(DocumentFile dir, String prefix, List<SourceEntry> out) throws Exception {
        DocumentFile[] children = dir.listFiles();
        if (children == null) return;
        for (DocumentFile child : children) {
            String name = child.getName();
            if (name == null || name.isEmpty()) continue;
            String rel = prefix.isEmpty() ? name : (prefix + "/" + name);
            if (isIgnoredPath(rel)) continue;
            if (child.isDirectory()) {
                collectDocumentTreeEntries(child, rel, out);
            } else if (child.isFile()) {
                try (InputStream is = getContentResolver().openInputStream(child.getUri())) {
                    if (is != null) {
                        out.add(new SourceEntry(rel, readAllStreamBytes(is)));
                    }
                }
            }
        }
    }

    private List<SourceEntry> extractZipEntries(byte[] zipBytes) throws Exception {
        List<SourceEntry> list = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String rel = entry.getName().replace("\\", "/").replaceAll("^/+", "");
                if (!rel.isEmpty() && !isIgnoredPath(rel)) {
                    list.add(new SourceEntry(rel, readAllStreamBytes(zis)));
                }
                zis.closeEntry();
            }
        }
        return list;
    }

    private List<SourceEntry> collectSourceEntries(boolean[] outIsDirectoryOrArchive) throws Exception {
        List<SourceEntry> entries = new ArrayList<>();
        String rawText = etSourcePath.getText().toString().trim();

        if (pickedTreeUri != null) {
            DocumentFile rootDoc = DocumentFile.fromTreeUri(this, pickedTreeUri);
            if (rootDoc == null || !rootDoc.exists()) {
                throw new Exception("Đường dẫn file hoặc thư mục nguồn không tồn tại.");
            }
            collectDocumentTreeEntries(rootDoc, "", entries);
            if (entries.isEmpty()) throw new Exception("Không có file hợp lệ nào để tải lên.");
            outIsDirectoryOrArchive[0] = true;
            return entries;
        }

        if (pickedFileUri != null) {
            try (InputStream is = getContentResolver().openInputStream(pickedFileUri)) {
                if (is == null) throw new Exception("Đường dẫn file hoặc thư mục nguồn không tồn tại.");
                byte[] bytes = readAllStreamBytes(is);
                if (treatPickedFileAsZip) {
                    List<SourceEntry> zipped = extractZipEntries(bytes);
                    if (zipped.isEmpty()) throw new Exception("Không có file hợp lệ nào để tải lên.");
                    outIsDirectoryOrArchive[0] = true;
                    return zipped;
                }
                outIsDirectoryOrArchive[0] = false;
                String fname = (pickedFileName == null || pickedFileName.isEmpty()) ? "uploaded_file" : pickedFileName;
                entries.add(new SourceEntry(fname, bytes));
                return entries;
            }
        }

        if (rawText.isEmpty()) {
            throw new Exception("Đường dẫn file hoặc thư mục nguồn không tồn tại.");
        }

        if (rawText.startsWith("content://")) {
            Uri u = Uri.parse(rawText);
            if (DocumentsContract.isTreeUri(u)) {
                DocumentFile rootDoc = DocumentFile.fromTreeUri(this, u);
                if (rootDoc != null && rootDoc.exists()) {
                    collectDocumentTreeEntries(rootDoc, "", entries);
                    if (entries.isEmpty()) throw new Exception("Không có file hợp lệ nào để tải lên.");
                    outIsDirectoryOrArchive[0] = true;
                    return entries;
                }
            }
            try (InputStream is = getContentResolver().openInputStream(u)) {
                if (is != null) {
                    byte[] bytes = readAllStreamBytes(is);
                    String fname = queryDisplayName(u);
                    if (fname.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                        outIsDirectoryOrArchive[0] = true;
                        return extractZipEntries(bytes);
                    }
                    outIsDirectoryOrArchive[0] = false;
                    entries.add(new SourceEntry(fname, bytes));
                    return entries;
                }
            }
        }

        File local = new File(rawText);
        if (!local.exists()) {
            throw new Exception("Đường dẫn file hoặc thư mục nguồn không tồn tại.");
        }
        if (local.isDirectory()) {
            collectLocalDirEntries(local, "", entries);
            if (entries.isEmpty()) throw new Exception("Không có file hợp lệ nào để tải lên.");
            outIsDirectoryOrArchive[0] = true;
            return entries;
        }

        try (FileInputStream fis = new FileInputStream(local)) {
            byte[] bytes = readAllStreamBytes(fis);
            if (local.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                outIsDirectoryOrArchive[0] = true;
                return extractZipEntries(bytes);
            }
            outIsDirectoryOrArchive[0] = false;
            entries.add(new SourceEntry(local.getName(), bytes));
            return entries;
        }
    }

    private List<String> getExistingBlobPaths(String token, String owner, String repo, String commitSha) throws Exception {
        String commitStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits/" + commitSha, token, null);
        String treeSha = new JSONObject(commitStr).getJSONObject("tree").getString("sha");
        String treeStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees/" + treeSha + "?recursive=1", token, null);
        JSONArray arr = new JSONObject(treeStr).optJSONArray("tree");
        List<String> paths = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.getJSONObject(i);
                if ("blob".equals(item.optString("type", ""))) {
                    String p = item.optString("path", "");
                    if (!p.isEmpty()) paths.add(p);
                }
            }
        }
        return paths;
    }

    private String pushSourceToGitHub(
            String token,
            String owner,
            String repo,
            String branch,
            TargetInfo parsedTarget,
            boolean wipeAllTargetScope,
            boolean[] isDirOrZip,
            List<SourceEntry> entries) throws Exception {

        String targetBranch = resolveTargetBranch(token, owner, repo, branch);
        String refStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/ref/heads/" + URLEncoder.encode(targetBranch, "UTF-8"), token, null);
        String latestCommitSha = new JSONObject(refStr).getJSONObject("object").getString("sha");

        String cleanRemote = normalizeRemotePath(parsedTarget != null ? parsedTarget.path : "");
        JSONArray treeItems = new JSONArray();
        Set<String> keptOrAddedPaths = new HashSet<>();

        boolean treatAsSingleFile = !isDirOrZip[0] && entries.size() == 1;
        if (treatAsSingleFile) {
            SourceEntry single = entries.get(0);
            String remoteFilePath;
            if (cleanRemote.isEmpty()) {
                remoteFilePath = single.relPath;
            } else if (parsedTarget != null && parsedTarget.isFile) {
                remoteFilePath = cleanRemote;
            } else if (parsedTarget != null && parsedTarget.isDirectory) {
                remoteFilePath = cleanRemote + "/" + single.relPath;
            } else {
                boolean looksLikeFile = cleanRemote.contains(".") && !cleanRemote.endsWith("/");
                remoteFilePath = looksLikeFile ? cleanRemote : (cleanRemote + "/" + single.relPath);
            }

            JSONObject blobReq = new JSONObject();
            blobReq.put("content", Base64.encodeToString(single.bytes, Base64.NO_WRAP));
            blobReq.put("encoding", "base64");
            JSONObject blobRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/blobs", token, blobReq.toString()));

            JSONObject node = new JSONObject();
            node.put("path", remoteFilePath);
            node.put("mode", "100644");
            node.put("type", "blob");
            node.put("sha", blobRes.getString("sha"));
            treeItems.put(node);
            keptOrAddedPaths.add(remoteFilePath);

            if (wipeAllTargetScope) {
                List<String> existingPaths = getExistingBlobPaths(token, owner, repo, latestCommitSha);
                int deletedCount = 0;
                for (String oldPath : existingPaths) {
                    if (oldPath.equalsIgnoreCase(remoteFilePath)) {
                        JSONObject delNode = new JSONObject();
                        delNode.put("path", oldPath);
                        delNode.put("mode", "100644");
                        delNode.put("type", "blob");
                        delNode.put("sha", JSONObject.NULL);
                        treeItems.put(delNode);
                        deletedCount++;
                    }
                }
                if (deletedCount > 0) {
                    log("   Đã xóa sạch " + deletedCount + " file cũ trong phạm vi '/" + remoteFilePath + "'.");
                }
            }
            log("   Ghi đè file lẻ -> " + remoteFilePath);
        } else {
            if (parsedTarget != null && parsedTarget.isFile) {
                throw new Exception("Nguồn đang chọn là THƯ MỤC nhưng Đích đến lại trỏ tới một FILE đơn.");
            }

            int uploaded = 0;
            for (SourceEntry item : entries) {
                String remoteFilePath = cleanRemote.isEmpty() ? item.relPath : (cleanRemote + "/" + item.relPath);
                JSONObject blobReq = new JSONObject();
                blobReq.put("content", Base64.encodeToString(item.bytes, Base64.NO_WRAP));
                blobReq.put("encoding", "base64");
                JSONObject blobRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/blobs", token, blobReq.toString()));

                JSONObject node = new JSONObject();
                node.put("path", remoteFilePath);
                node.put("mode", "100644");
                node.put("type", "blob");
                node.put("sha", blobRes.getString("sha"));
                treeItems.put(node);
                keptOrAddedPaths.add(remoteFilePath);
                uploaded++;

                if (remoteFilePath.toLowerCase(Locale.ROOT).startsWith(".github/")) {
                    log("   [Workflow] " + remoteFilePath);
                } else if (uploaded % 15 == 0) {
                    log("   Đã tải " + uploaded + " file...");
                }
            }

            if (uploaded == 0) {
                throw new Exception("Không có file hợp lệ nào để tải lên.");
            }

            if (wipeAllTargetScope) {
                List<String> existingPaths = getExistingBlobPaths(token, owner, repo, latestCommitSha);
                String prefix = cleanRemote.isEmpty() ? "" : (cleanRemote + "/");
                int deletedCount = 0;
                for (String oldPath : existingPaths) {
                    boolean inScope = prefix.isEmpty() || oldPath.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT));
                    if (inScope && !keptOrAddedPaths.contains(oldPath)) {
                        JSONObject delNode = new JSONObject();
                        delNode.put("path", oldPath);
                        delNode.put("mode", "100644");
                        delNode.put("type", "blob");
                        delNode.put("sha", JSONObject.NULL);
                        treeItems.put(delNode);
                        deletedCount++;
                    }
                }
                log("   Đã xóa sạch " + deletedCount + " file cũ trong phạm vi '" + (cleanRemote.isEmpty() ? "/" : "/" + cleanRemote) + "'.");
            }

            log("   Đã đẩy " + uploaded + " file mới vào đích: " + (cleanRemote.isEmpty() ? "/" : "/" + cleanRemote));
        }

        JSONObject treePayload = new JSONObject();
        treePayload.put("base_tree", latestCommitSha);
        treePayload.put("tree", treeItems);
        JSONObject treeRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees", token, treePayload.toString()));
        String newTreeSha = treeRes.getString("sha");

        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date());
        JSONObject commitPayload = new JSONObject();
        commitPayload.put("message", "Replace " + (cleanRemote.isEmpty() ? "repo" : cleanRemote) + " " + ts);
        commitPayload.put("tree", newTreeSha);
        commitPayload.put("parents", new JSONArray().put(latestCommitSha));
        JSONObject commitRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits", token, commitPayload.toString()));
        String newCommitSha = commitRes.getString("sha");

        JSONObject patchPayload = new JSONObject();
        patchPayload.put("sha", newCommitSha);
        patchPayload.put("force", true);
        apiRequest("PATCH", "https://api.github.com/repos/" + owner + "/" + repo + "/git/refs/heads/" + URLEncoder.encode(targetBranch, "UTF-8"), token, patchPayload.toString());

        String shortSha = newCommitSha.length() >= 7 ? newCommitSha.substring(0, 7) : newCommitSha;
        log("Hoàn tất trên nhánh '" + targetBranch + "' | Commit: " + shortSha);
        return newCommitSha;
    }

    private String actionPushSource(boolean wipeAllTargetScope) throws Exception {
        String token = requireToken();
        TargetInfo target = parseTarget(getRemoteTargetInput());
        applyTargetToInputs(target);
        String[] orp = requireOwnerRepo(token);
        String owner = orp[0];
        String repo = orp[1];
        String branch = etBranch.getText().toString().trim();

        String targetDesc = target.path.isEmpty() ? "(gốc repo)" : "/" + target.path;
        log("Đang xóa sạch đích " + targetDesc + " và đẩy mới...");

        boolean[] isDirOrZip = new boolean[1];
        List<SourceEntry> entries = collectSourceEntries(isDirOrZip);
        String sha = pushSourceToGitHub(token, owner, repo, branch, target, wipeAllTargetScope, isDirOrZip, entries);
        updateRemoteTargetOptions(scanRepoPaths(token, owner, repo, branch), getRemoteTargetInput());
        return sha;
    }

    private void actionCheckUser() throws Exception {
        String token = requireToken();
        JSONObject user = new JSONObject(apiRequest("GET", "https://api.github.com/user", token, null));
        String login = user.optString("login", "");
        String name = user.optString("name", "");
        if ("null".equalsIgnoreCase(name)) name = "";
        final String fLogin = login;
        runOnUiThread(() -> {
            if (!fLogin.isEmpty()) etOwner.setText(fLogin);
        });
        List<JSONObject> repos = fetchAllRepos(token);
        updateRepoListOptions(repos);
        if (!fLogin.isEmpty() && !getRepoInput().isEmpty()) {
            String br = etBranch.getText().toString().trim();
            updateRemoteTargetOptions(scanRepoPaths(token, fLogin, getRepoInput(), br), null);
        }
        savePrefs();
        log("User hợp lệ: " + login + (name.isEmpty() ? "" : " (" + name + ") | Tổng repo: " + repos.size()));
    }

    private void promptCreateRepo() {
        String repoName = getRepoInput();
        if (repoName.isEmpty()) {
            logError("Vui lòng nhập Tên repo mới!", null);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Chọn chế độ Repository")
                .setMessage("Chọn chế độ cho repository '" + repoName + "':\n\n- YES: Công khai (Public)\n- NO: Không công khai (Private)")
                .setPositiveButton("YES (Public)", (d, w) -> runAsync(() -> actionCreateRepo(false)))
                .setNegativeButton("NO (Private)", (d, w) -> runAsync(() -> actionCreateRepo(true)))
                .setNeutralButton("Hủy", null)
                .show();
    }

    private void actionCreateRepo(boolean isPrivate) throws Exception {
        String token = requireToken();
        String repoName = getRepoInput();
        log("Đang tạo repo '" + repoName + "' (" + (isPrivate ? "Private" : "Public") + ")...");
        JSONObject payload = new JSONObject();
        payload.put("name", repoName);
        payload.put("private", isPrivate);
        payload.put("auto_init", true);

        JSONObject res = new JSONObject(apiRequest("POST", "https://api.github.com/user/repos", token, payload.toString()));
        JSONObject ownerObj = res.optJSONObject("owner");
        final String login = ownerObj != null ? ownerObj.optString("login", etOwner.getText().toString().trim()) : etOwner.getText().toString().trim();
        final String defBranch = res.optString("default_branch", "main");
        runOnUiThread(() -> {
            etOwner.setText(login);
            etBranch.setText(defBranch);
        });
        try { updateRepoListOptions(fetchAllRepos(token)); } catch (Exception ignored) {}
        savePrefs();
        log("Tạo thành công: " + res.optString("full_name", repoName) + " -> " + res.optString("html_url", ""));
    }

    private void actionRepoInfo() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject info = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1], token, null));
        String defBr = info.optString("default_branch", "main");
        updateRemoteTargetOptions(scanRepoPaths(token, orp[0], orp[1], defBr), null);
        log("Repo: " + info.optString("full_name")
                + " | Branch mặc định: " + defBr
                + " | Private: " + info.optBoolean("private")
                + " | URL: " + info.optString("html_url"));
    }

    private void actionOpenWeb() {
        String owner = etOwner.getText().toString().trim();
        String repo = getRepoInput();
        if (owner.isEmpty() || repo.isEmpty()) return;
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/" + owner + "/" + repo)));
    }

    private void actionDownloadRepoZip() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String owner = orp[0];
        String repo = orp[1];
        String targetBranch = resolveTargetBranch(token, owner, repo, etBranch.getText().toString().trim());

        String zipUrl = "https://api.github.com/repos/" + owner + "/" + repo + "/zipball/" + URLEncoder.encode(targetBranch, "UTF-8");
        log("Đang tải toàn bộ mã nguồn repo '" + owner + "/" + repo + "' (nhánh '" + targetBranch + "')...");
        byte[] zipBytes = downloadBytes(zipUrl, token);

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String fileName = sanitizeNamePart(repo) + "_" + sanitizeNamePart(targetBranch) + "_" + stamp + ".zip";
        List<String> savedPaths = new ArrayList<>();
        saveFileToDownloads("Repo_Backup", fileName, zipBytes, savedPaths);

        for (String p : savedPaths) {
            log("Đã tải repo thành công (" + (zipBytes.length / 1024) + " KB) -> " + p);
        }
    }

    private void listRepoContentsRecursive(String token, String owner, String repo, String branch) {
        try {
            String targetBranch = resolveTargetBranch(token, owner, repo, branch);
            String refStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/ref/heads/" + URLEncoder.encode(targetBranch, "UTF-8"), token, null);
            String commitSha = new JSONObject(refStr).getJSONObject("object").getString("sha");
            String commitStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits/" + commitSha, token, null);
            String treeSha = new JSONObject(commitStr).getJSONObject("tree").getString("sha");
            String treeStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees/" + treeSha + "?recursive=1", token, null);
            JSONArray entries = new JSONObject(treeStr).optJSONArray("tree");

            List<String> dirs = new ArrayList<>();
            List<String> files = new ArrayList<>();
            if (entries != null) {
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject entry = entries.getJSONObject(i);
                    String type = entry.optString("type", "");
                    String path = entry.optString("path", "");
                    if (path.isEmpty()) continue;
                    if ("tree".equals(type)) dirs.add(path + "/");
                    else if ("blob".equals(type)) files.add(path);
                }
            }

            log("   Cây thư mục & file hiện có trên '" + owner + "/" + repo + "' (" + targetBranch + "): " + dirs.size() + " thư mục, " + files.size() + " file");
            for (String d : dirs) {
                log("      [DIR]  " + d);
            }
            for (String f : files) {
                log("      [FILE] " + f);
            }
        } catch (Exception ex) {
            logError("Không liệt kê được cây file của '" + owner + "/" + repo + "': " + ex.getMessage(), null);
        }
    }

    private void actionListAllRepos() throws Exception {
        String token = requireToken();
        List<JSONObject> all = fetchAllRepos(token);
        updateRepoListOptions(all);
        log("=== DANH SÁCH TẤT CẢ REPOSITORY (" + all.size() + ") ===");
        int idx = 1;
        for (JSONObject r : all) {
            String fullName = r.optString("full_name", "");
            boolean isPriv = r.optBoolean("private", false);
            String defBranch = r.optString("default_branch", "main");
            String lang = r.optString("language", "-");
            if (lang == null || lang.trim().isEmpty() || "null".equalsIgnoreCase(lang)) lang = "-";
            String updated = r.optString("updated_at", "");
            if (updated.length() >= 10) updated = updated.substring(0, 10);
            String htmlUrl = r.optString("html_url", "");

            log(idx + ". " + fullName + " [" + (isPriv ? "Private" : "Public") + "] | Branch: " + defBranch + " | Lang: " + lang + " | Cập nhật: " + updated);
            log("   URL: " + htmlUrl);

            String[] parts = fullName.split("/");
            if (parts.length == 2) {
                listRepoContentsRecursive(token, parts[0], parts[1], defBranch);
            }
            idx++;
        }
    }

    private Date triggerFirstWorkflow(String token, String owner, String repo, String branch) throws Exception {
        String targetBranch = resolveTargetBranch(token, owner, repo, branch);
        JSONObject wfRoot = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/workflows", token, null));
        JSONArray wfs = wfRoot.optJSONArray("workflows");
        if (wfs == null || wfs.length() == 0) {
            throw new Exception("Repository chưa có workflow nào (https://github.com/" + owner + "/" + repo + "/actions).");
        }
        JSONObject wf = wfs.getJSONObject(0);
        long wfId = wf.getLong("id");
        String wfName = wf.optString("name", String.valueOf(wfId));

        Date dispatchedAt = new Date();
        JSONObject body = new JSONObject();
        body.put("ref", targetBranch);
        apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/workflows/" + wfId + "/dispatches", token, body.toString());
        log("Đã gửi chạy workflow '" + wfName + "' trên nhánh '" + targetBranch + "'.");
        return dispatchedAt;
    }

    private void actionRunWorkflow() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        triggerFirstWorkflow(token, orp[0], orp[1], etBranch.getText().toString().trim());
    }

    private void actionStatus() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject root = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1] + "/actions/runs?per_page=1", token, null));
        JSONArray runs = root.optJSONArray("workflow_runs");
        if (runs == null || runs.length() == 0) {
            log("Chưa có lượt chạy Actions nào | Link: https://github.com/" + orp[0] + "/" + orp[1] + "/actions");
            return;
        }
        JSONObject r = runs.getJSONObject(0);
        log("Run #" + r.optLong("id")
                + " | Status: " + r.optString("status")
                + " | Conclusion: " + r.optString("conclusion")
                + " | URL: " + r.optString("html_url"));
    }

    private void logFailedWorkflowDetails(String token, String owner, String repo, long runId, String conclusion) {
        String runUrl = "https://github.com/" + owner + "/" + repo + "/actions/runs/" + runId;
        log("   === CHI TIẾT LỖI WORKFLOW RUN #" + runId + " (" + conclusion + ") ===");
        log("   Link Run: " + runUrl);
        try {
            String jobsStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs/" + runId + "/jobs?per_page=50", token, null);
            JSONArray jobs = new JSONObject(jobsStr).optJSONArray("jobs");
            if (jobs == null) return;

            for (int i = 0; i < jobs.length(); i++) {
                JSONObject job = jobs.getJSONObject(i);
                String jName = job.optString("name", "Job");
                String jConc = job.optString("conclusion", "");
                long jobId = job.optLong("id", 0);

                if ("failure".equals(jConc) || "cancelled".equals(jConc) || "timed_out".equals(jConc)) {
                    log("   [JOB FAIL] " + jName + " -> " + jConc + " | Link: " + runUrl);
                    JSONArray steps = job.optJSONArray("steps");
                    if (steps != null) {
                        for (int s = 0; s < steps.length(); s++) {
                            JSONObject step = steps.getJSONObject(s);
                            String sName = step.optString("name", "Step");
                            String sConc = step.optString("conclusion", "");
                            if ("failure".equals(sConc) || "cancelled".equals(sConc) || "timed_out".equals(sConc)) {
                                log("      [STEP FAIL] " + sName + " (" + sConc + ") | Link: " + runUrl);
                            }
                        }
                    }

                    if (jobId > 0) {
                        try {
                            String rawLog = new String(downloadBytes("https://api.github.com/repos/" + owner + "/" + repo + "/actions/jobs/" + jobId + "/logs", token), StandardCharsets.UTF_8);
                            if (!rawLog.trim().isEmpty()) {
                                String[] lines = rawLog.split("\\r?\\n");
                                int matched = 0;
                                for (String line : lines) {
                                    String low = line.toLowerCase(Locale.ROOT);
                                    boolean isErr = low.contains("error") || low.contains("failed") || low.contains("exception")
                                            || low.contains("exit code") || low.contains("aapt") || low.contains("resource")
                                            || low.contains("##[error]");
                                    if (isErr) {
                                        log("         " + line.trim());
                                        matched++;
                                        if (matched >= 60) break;
                                    }
                                }
                                if (matched == 0) {
                                    int start = Math.max(0, lines.length - 25);
                                    for (int k = start; k < lines.length; k++) {
                                        if (!lines[k].trim().isEmpty()) {
                                            log("         " + lines[k].trim());
                                        }
                                    }
                                }
                            }
                        } catch (Exception lex) {
                            log("      Không đọc được raw log job #" + jobId + ": " + lex.getMessage() + " | Link: " + runUrl);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log("   Không lấy được chi tiết job/step: " + ex.getMessage() + " | Link: " + runUrl);
        }
    }

    private long waitWorkflowCompleted(String token, String owner, String repo, String headSha) throws Exception {
        while (true) {
            Thread.sleep(8000);
            String url = "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs?head_sha=" + headSha;
            JSONArray runs = new JSONObject(apiRequest("GET", url, token, null)).optJSONArray("workflow_runs");
            if (runs == null || runs.length() == 0) {
                log("   Đang đợi GitHub Actions nhận commit...");
                continue;
            }
            JSONObject latest = runs.getJSONObject(0);
            long runId = latest.getLong("id");
            String status = latest.optString("status", "");
            String conclusion = latest.optString("conclusion", "");
            log("   Run #" + runId + " - Status: " + status + (conclusion.isEmpty() ? "" : " (" + conclusion + ")"));

            if ("completed".equals(status)) {
                if (!"success".equals(conclusion)) {
                    logFailedWorkflowDetails(token, owner, repo, runId, conclusion);
                    throw new Exception("Workflow kết thúc với trạng thái: " + conclusion + " | Link: https://github.com/" + owner + "/" + repo + "/actions/runs/" + runId);
                }
                return runId;
            }
        }
    }

    private long waitLatestBranchRunCompleted(String token, String owner, String repo, String branch, Date dispatchedAtUtc) throws Exception {
        String targetBranch = resolveTargetBranch(token, owner, repo, branch);
        Long trackedRunId = null;
        while (true) {
            Thread.sleep(8000);
            String url = "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs?branch=" + URLEncoder.encode(targetBranch, "UTF-8") + "&per_page=5";
            JSONArray runs = new JSONObject(apiRequest("GET", url, token, null)).optJSONArray("workflow_runs");

            JSONObject targetRun = null;
            if (runs != null) {
                for (int i = 0; i < runs.length(); i++) {
                    JSONObject r = runs.getJSONObject(i);
                    long id = r.getLong("id");
                    if (trackedRunId != null && id == trackedRunId) {
                        targetRun = r;
                        break;
                    }
                    if (trackedRunId == null) {
                        String createdStr = r.optString("created_at", "");
                        if (!createdStr.isEmpty()) {
                            Date createdDate = parseIsoDate(createdStr);
                            if (createdDate != null && createdDate.getTime() >= dispatchedAtUtc.getTime() - 10000L) {
                                trackedRunId = id;
                                targetRun = r;
                                break;
                            }
                        }
                    }
                }
            }

            if (targetRun == null) {
                log("   Đang đợi GitHub Actions khởi tạo run trên nhánh '" + targetBranch + "'...");
                continue;
            }

            long runId = targetRun.getLong("id");
            String status = targetRun.optString("status", "");
            String conclusion = targetRun.optString("conclusion", "");
            log("   Run #" + runId + " - Status: " + status + (conclusion.isEmpty() ? "" : " (" + conclusion + ")"));

            if ("completed".equals(status)) {
                if (!"success".equals(conclusion)) {
                    logFailedWorkflowDetails(token, owner, repo, runId, conclusion);
                    throw new Exception("Workflow kết thúc với trạng thái: " + conclusion + " | Link: https://github.com/" + owner + "/" + repo + "/actions/runs/" + runId);
                }
                return runId;
            }
        }
    }

    private Date parseIsoDate(String isoStr) {
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd'T'HH:mm:ssXXX"
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p, Locale.US);
                if (p.endsWith("'Z'")) {
                    sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                }
                return sdf.parse(isoStr);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void saveFileToDownloads(String subFolder, String fileName, byte[] data, List<String> savedPaths) throws Exception {
        if (data == null || data.length == 0) {
            throw new Exception("Không có dữ liệu file để lưu: " + fileName);
        }
        String cleanSub = normalizeRemotePath(subFolder);
        if (cleanSub.isEmpty()) cleanSub = "APK_Output";

        StringBuilder errors = new StringBuilder();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                String relPath = Environment.DIRECTORY_DOWNLOADS + "/" + cleanSub;
                String mime = fileName.toLowerCase(Locale.ROOT).endsWith(".apk")
                        ? "application/vnd.android.package-archive"
                        : "application/octet-stream";
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, mime);
                values.put(MediaStore.Downloads.RELATIVE_PATH, relPath);
                values.put(MediaStore.Downloads.IS_PENDING, 1);

                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    throw new Exception("MediaStore trả về Uri null cho " + relPath + "/" + fileName);
                }
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) {
                        throw new Exception("Không mở được OutputStream cho " + fileName);
                    }
                    os.write(data);
                    os.flush();
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, values, null, null);
                savedPaths.add("Download/" + cleanSub + "/" + fileName);
                return;
            } catch (Exception ex) {
                errors.append("MediaStore: ").append(ex.getMessage());
            }
        }

        File[] candidateDirs = new File[]{
                new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), cleanSub),
                new File("/storage/emulated/0/Download/" + cleanSub),
                new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), cleanSub),
                new File(getFilesDir(), cleanSub)
        };

        for (File outDir : candidateDirs) {
            if (outDir == null) continue;
            try {
                if (!outDir.exists() && !outDir.mkdirs() && !outDir.isDirectory()) {
                    throw new Exception("mkdirs() trả về false");
                }
                File targetFile = new File(outDir, fileName);
                try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                    fos.write(data);
                    fos.flush();
                }
                savedPaths.add(targetFile.getAbsolutePath());
                return;
            } catch (Exception ioEx) {
                if (errors.length() > 0) errors.append(" | ");
                errors.append(outDir.getAbsolutePath()).append(": ").append(ioEx.getMessage());
            }
        }

        throw new Exception("Lưu file thất bại (" + fileName + "): " + errors.toString());
    }

    public static class BackgroundKeepAliveService extends Service {
        @Override
        public void onCreate() {
            super.onCreate();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(
                            CHANNEL_ID,
                            "Auto Build APK Background",
                            NotificationManager.IMPORTANCE_LOW
                    );
                    ch.setDescription("Duy trì tiến trình đồng bộ GitHub và tải APK khi chạy nền");
                    nm.createNotificationChannel(ch);
                }
            }
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            String text = (intent != null && intent.getStringExtra("status_text") != null)
                    ? intent.getStringExtra("status_text")
                    : "Đang chạy nền tác vụ build / tải APK...";

            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags);

            Notification notification = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setContentTitle("Auto Build APK")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentIntent(pendingIntent)
                    .setOngoing(true)
                    .build();

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } else {
                    startForeground(NOTIF_ID, notification);
                }
            } catch (Throwable ignored) {
            }
            return START_STICKY;
        }

        @Override
        public void onDestroy() {
            try {
                stopForeground(true);
            } catch (Exception ignored) {
            }
            super.onDestroy();
        }

        @Override
        public IBinder onBind(Intent intent) {
            return null;
        }
    }

    private JSONObject ensureReleaseForTag(String token, String owner, String repo, String tag) throws Exception {
        String encodedTag = URLEncoder.encode(tag, "UTF-8");
        try {
            String existingStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/releases/tags/" + encodedTag, token, null);
            return new JSONObject(existingStr);
        } catch (Exception ignored) {
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new Date());
            JSONObject body = new JSONObject();
            body.put("tag_name", tag);
            body.put("name", "Release " + tag);
            body.put("body", "Automated build " + tag + " (" + ts + ")");
            body.put("draft", false);
            body.put("prerelease", false);
            String createdStr = apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/releases", token, body.toString());
            return new JSONObject(createdStr);
        }
    }

    private void attachApkToRelease(String token, String owner, String repo, String tag, String apkFileName, byte[] apkBytes) throws Exception {
        JSONObject release = ensureReleaseForTag(token, owner, repo, tag);
        long releaseId = release.optLong("id", 0);
        String releaseHtmlUrl = release.optString("html_url", "https://github.com/" + owner + "/" + repo + "/releases/tag/" + tag);
        String uploadUrlTemplate = release.optString("upload_url", "");
        if (uploadUrlTemplate.isEmpty()) {
            throw new Exception("Không lấy được upload_url của Release | Link: " + releaseHtmlUrl);
        }

        JSONArray existingAssets = release.optJSONArray("assets");
        if (existingAssets != null) {
            for (int i = 0; i < existingAssets.length(); i++) {
                JSONObject asset = existingAssets.getJSONObject(i);
                if (apkFileName.equals(asset.optString("name", ""))) {
                    long assetId = asset.optLong("id", 0);
                    if (assetId > 0) {
                        apiRequest("DELETE", "https://api.github.com/repos/" + owner + "/" + repo + "/releases/assets/" + assetId, token, null);
                    }
                }
            }
        }

        String baseUploadUrl = uploadUrlTemplate.contains("{")
                ? uploadUrlTemplate.substring(0, uploadUrlTemplate.indexOf('{'))
                : uploadUrlTemplate;
        String uploadUrl = baseUploadUrl + "?name=" + URLEncoder.encode(apkFileName, "UTF-8");
        uploadBinaryRequest("POST", uploadUrl, token, "application/vnd.android.package-archive", apkBytes);
        log("Đã đính kèm APK '" + apkFileName + "' lên Release '" + tag + "' (ID #" + releaseId + ") -> " + releaseHtmlUrl);
    }

    private void downloadRunArtifact(String token, String owner, String repo, long runId) throws Exception {
        String runLink = "https://github.com/" + owner + "/" + repo + "/actions/runs/" + runId;
        JSONObject artRoot = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs/" + runId + "/artifacts", token, null));
        JSONArray arts = artRoot.optJSONArray("artifacts");
        if (arts == null || arts.length() == 0) {
            throw new Exception("Không tìm thấy Artifact nào cho lượt chạy này | Link: " + runLink);
        }
        JSONObject first = arts.getJSONObject(0);
        String artName = first.optString("name", "artifact");
        String dlUrl = first.optString("archive_download_url", "");
        byte[] zipBytes = downloadBytes(dlUrl, token);

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String subFolder = "APK_Output/Build_" + stamp;
        List<String> savedPaths = new ArrayList<>();

        String tag = currentTag();
        String baseApkPrefix = sanitizeNamePart(repo) + "_" + sanitizeNamePart(tag);
        int apkIndex = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                String safeName = new File(entry.getName()).getName();
                if (safeName != null && !safeName.isEmpty()) {
                    byte[] fileBytes = readAllStreamBytes(zis);
                    String finalName = safeName;
                    if (safeName.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apkIndex++;
                        finalName = (apkIndex == 1 ? baseApkPrefix : (baseApkPrefix + "_" + apkIndex)) + ".apk";
                    }
                    saveFileToDownloads(subFolder, finalName, fileBytes, savedPaths);
                }
                zis.closeEntry();
            }
        }
        if (savedPaths.isEmpty()) {
            throw new Exception("Gói Artifact rỗng, không có file bên trong | Link: " + runLink);
        }
        log("Đã tải và giải nén '" + artName + "' (" + savedPaths.size() + " file) vào Download/" + subFolder + ":");
        for (String p : savedPaths) {
            log("   -> " + p);
        }
    }

    private void actionDownloadLatestArtifact() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject root = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1] + "/actions/runs?per_page=1", token, null));
        JSONArray runs = root.optJSONArray("workflow_runs");
        if (runs == null || runs.length() == 0) {
            throw new Exception("Không có lượt chạy workflow nào | Link: https://github.com/" + orp[0] + "/" + orp[1] + "/actions");
        }
        long runId = runs.getJSONObject(0).getLong("id");
        downloadRunArtifact(token, orp[0], orp[1], runId);
    }

    private void actionCreateRelease() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String tag = currentTag();
        JSONObject release = ensureReleaseForTag(token, orp[0], orp[1], tag);
        log("Release sẵn sàng: " + release.optString("html_url", "https://github.com/" + orp[0] + "/" + orp[1] + "/releases/tag/" + tag));
    }

    private void actionBuildFromRepo() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String owner = orp[0];
        String repo = orp[1];
        String branch = resolveTargetBranch(token, owner, repo, etBranch.getText().toString().trim());

        log("Bước 1/3: Kích hoạt workflow theo code hiện có trên '" + owner + "/" + repo + "' (nhánh '" + branch + "')...");
        Date dispatchedAtUtc = triggerFirstWorkflow(token, owner, repo, branch);

        log("Bước 2/3: Đợi GitHub Actions build APK từ repo...");
        long runId = waitLatestBranchRunCompleted(token, owner, repo, branch, dispatchedAtUtc);

        log("Bước 3/3: Tải và đổi tên APK theo Repo + Tag...");
        downloadRunArtifact(token, owner, repo, runId);
    }

    private void actionFullFlow() throws Exception {
        String token = requireToken();
        TargetInfo parsed = parseTarget(getRemoteTargetInput());
        applyTargetToInputs(parsed);
        String[] orp = requireOwnerRepo(token);
        String owner = orp[0];
        String repo = orp[1];
        String branch = resolveTargetBranch(token, owner, repo, etBranch.getText().toString().trim());

        log("Bước 1/3: Xóa sạch toàn bộ nội dung đích và đẩy mới toàn bộ...");
        String headSha = actionPushSource(true);

        log("Bước 2/3: Đợi GitHub Actions build APK...");
        long runId = waitWorkflowCompleted(token, owner, repo, headSha);

        log("Bước 3/3: Tải và đổi tên APK theo Repo + Tag...");
        downloadRunArtifact(token, owner, repo, runId);
    }

    @Override
    protected void onDestroy() {
        releaseWakeLockAndService();
        super.onDestroy();
        executor.shutdownNow();
    }
}
