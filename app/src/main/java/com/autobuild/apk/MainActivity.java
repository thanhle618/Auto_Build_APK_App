package com.autobuild.apk;

import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "auto_build_apk_prefs";
    private EditText etSourcePath, etOwner, etRepo, etBranch, etTag, etRemoteTarget, etToken, etLog;
    private ProgressBar progressBar;
    private Uri pickedFileUri;
    private Uri pickedTreeUri;
    private String pickedFileName = "";
    private boolean treatPickedFileAsZip = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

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
        setContentView(R.layout.activity_main);

        etSourcePath = findViewById(R.id.etSourcePath);
        etOwner = findViewById(R.id.etOwner);
        etRepo = findViewById(R.id.etRepo);
        etBranch = findViewById(R.id.etBranch);
        etTag = findViewById(R.id.etTag);
        etRemoteTarget = findViewById(R.id.etRemoteTarget);
        etToken = findViewById(R.id.etToken);
        etLog = findViewById(R.id.etLog);
        progressBar = findViewById(R.id.progressBar);

        findViewById(R.id.btnPickDir).setOnClickListener(v -> dirPickerLauncher.launch(null));
        findViewById(R.id.btnPickFile).setOnClickListener(v -> filePickerLauncher.launch(new String[]{"*/*"}));
        findViewById(R.id.btnPickZip).setOnClickListener(v -> zipPickerLauncher.launch(new String[]{"application/zip", "*/*"}));

        findViewById(R.id.btnCheckUser).setOnClickListener(v -> runAsync(this::actionCheckUser));
        findViewById(R.id.btnCreateRepo).setOnClickListener(v -> promptCreateRepo());
        findViewById(R.id.btnRepoInfo).setOnClickListener(v -> runAsync(this::actionRepoInfo));
        findViewById(R.id.btnOpenWeb).setOnClickListener(v -> actionOpenWeb());
        findViewById(R.id.btnDeleteRepo).setOnClickListener(v -> confirmDeleteRepo());
        findViewById(R.id.btnOverwriteTarget).setOnClickListener(v -> runAsync(() -> actionPushSource(false)));
        findViewById(R.id.btnRunWorkflow).setOnClickListener(v -> runAsync(this::actionRunWorkflow));
        findViewById(R.id.btnStatus).setOnClickListener(v -> runAsync(this::actionStatus));
        findViewById(R.id.btnDownloadArt).setOnClickListener(v -> runAsync(this::actionDownloadLatestArtifact));
        findViewById(R.id.btnCreateRelease).setOnClickListener(v -> runAsync(this::actionCreateRelease));
        findViewById(R.id.btnBuildFromRepo).setOnClickListener(v -> runAsync(this::actionBuildFromRepo));
        findViewById(R.id.btnAllRepos).setOnClickListener(v -> runAsync(this::actionListAllRepos));
        findViewById(R.id.btnFullFlow).setOnClickListener(v -> runAsync(this::actionFullFlow));
        findViewById(R.id.btnClearLog).setOnClickListener(v -> etLog.setText(""));

        loadPrefs();
        log("Auto Build APK v2.9.1 sẵn sàng.");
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
        etRepo.setText(prefs.getString("repo", ""));
        etBranch.setText(prefs.getString("branch", "main"));
        etTag.setText(prefs.getString("tag", "v1.0.0"));
        etRemoteTarget.setText(prefs.getString("remote_target", ""));
        etToken.setText(prefs.getString("token", ""));
    }

    private void savePrefs() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString("source", etSourcePath.getText().toString().trim())
                .putString("owner", etOwner.getText().toString().trim())
                .putString("repo", etRepo.getText().toString().trim())
                .putString("branch", etBranch.getText().toString().trim().isEmpty() ? "main" : etBranch.getText().toString().trim())
                .putString("tag", etTag.getText().toString().trim().isEmpty() ? "v1.0.0" : etTag.getText().toString().trim())
                .putString("remote_target", etRemoteTarget.getText().toString().trim())
                .putString("token", etToken.getText().toString().trim())
                .apply();
    }

    private void log(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        runOnUiThread(() -> {
            etLog.append("[" + ts + "] " + msg + "\n");
            etLog.setSelection(etLog.getText().length());
        });
    }

    private void setBusy(boolean busy) {
        runOnUiThread(() -> {
            progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);
            setButtonsEnabled(findViewById(android.R.id.content), !busy);
        });
    }

    private void setButtonsEnabled(View view, boolean enabled) {
        if (view instanceof Button && view.getId() != R.id.btnClearLog) {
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

    private void runAsync(ThrowingAction action) {
        savePrefs();
        setBusy(true);
        executor.execute(() -> {
            try {
                action.run();
            } catch (Exception ex) {
                log("LỖI: " + ex.getMessage());
            } finally {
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

    private TargetInfo parseTarget(String raw) {
        TargetInfo info = new TargetInfo();
        if (raw == null) return info;
        String t = raw.trim();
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

        info.path = t.replace("\\", "/").replaceAll("^/+|/+$", "");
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
            if (!info.repo.isEmpty()) etRepo.setText(info.repo);
            if (!info.branch.isEmpty()) etBranch.setText(info.branch);
        });
    }

    private String requireToken() throws Exception {
        String token = etToken.getText().toString().trim();
        if (token.isEmpty()) throw new Exception("Vui lòng nhập GitHub Personal Access Token (PAT).");
        return token;
    }

    private String[] requireOwnerRepo(String token) throws Exception {
        String owner = etOwner.getText().toString().trim();
        String repo = etRepo.getText().toString().trim();
        if (owner.isEmpty() || repo.isEmpty()) {
            throw new Exception("Vui lòng nhập Owner và Tên Repository.");
        }
        return new String[]{owner, repo};
    }

    private String apiRequest(String method, String urlStr, String token, String jsonBody) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "AutoBuildAPK-Android");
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
            throw new Exception("GitHub API (" + code + "): " + resp);
        }
        return resp;
    }

    private byte[] downloadBytes(String urlStr, String token) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "AutoBuildAPK-Android");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);

        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        if (code < 200 || code >= 300) {
            String err = readAllText(stream);
            conn.disconnect();
            throw new Exception("Tải thất bại (" + code + "): " + err);
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = stream.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        stream.close();
        conn.disconnect();
        return baos.toByteArray();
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
                throw new Exception("Không truy cập được thư mục đã chọn.");
            }
            collectDocumentTreeEntries(rootDoc, "", entries);
            if (entries.isEmpty()) throw new Exception("Thư mục không có file hợp lệ để đẩy.");
            outIsDirectoryOrArchive[0] = true;
            return entries;
        }

        if (pickedFileUri != null) {
            try (InputStream is = getContentResolver().openInputStream(pickedFileUri)) {
                if (is == null) throw new Exception("Không mở được file đã chọn.");
                byte[] bytes = readAllStreamBytes(is);
                if (treatPickedFileAsZip) {
                    List<SourceEntry> zipped = extractZipEntries(bytes);
                    if (zipped.isEmpty()) throw new Exception("File .zip rỗng hoặc chỉ chứa thư mục bỏ qua.");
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
            throw new Exception("Vui lòng chọn Thư mục, File hoặc .ZIP (hoặc nhập đường dẫn local).");
        }

        if (rawText.startsWith("content://")) {
            Uri u = Uri.parse(rawText);
            if (DocumentsContract.isTreeUri(u)) {
                DocumentFile rootDoc = DocumentFile.fromTreeUri(this, u);
                if (rootDoc != null && rootDoc.exists()) {
                    collectDocumentTreeEntries(rootDoc, "", entries);
                    if (entries.isEmpty()) throw new Exception("Thư mục không có file hợp lệ.");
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
            throw new Exception("Đường dẫn nguồn không tồn tại trên thiết bị: " + rawText);
        }
        if (local.isDirectory()) {
            collectLocalDirEntries(local, "", entries);
            if (entries.isEmpty()) throw new Exception("Thư mục không có file hợp lệ để đẩy.");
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

    private String pushTreeToGitHub(String token, String owner, String repo, String branch, String cleanRemote, List<SourceEntry> entries) throws Exception {
        String refStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/ref/heads/" + URLEncoder.encode(branch, "UTF-8"), token, null);
        String baseCommitSha = new JSONObject(refStr).getJSONObject("object").getString("sha");
        String baseCommitStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits/" + baseCommitSha, token, null);
        String baseTreeSha = new JSONObject(baseCommitStr).getJSONObject("tree").getString("sha");

        java.util.Set<String> newPaths = new java.util.HashSet<>();
        JSONArray treeArr = new JSONArray();
        int uploaded = 0;
        for (SourceEntry item : entries) {
            JSONObject blobReq = new JSONObject();
            blobReq.put("content", Base64.encodeToString(item.bytes, Base64.NO_WRAP));
            blobReq.put("encoding", "base64");
            JSONObject blobRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/blobs", token, blobReq.toString()));

            String fullRemotePath = cleanRemote.isEmpty() ? item.relPath : (cleanRemote + "/" + item.relPath);
            newPaths.add(fullRemotePath);
            JSONObject node = new JSONObject();
            node.put("path", fullRemotePath);
            node.put("mode", "100644");
            node.put("type", "blob");
            node.put("sha", blobRes.getString("sha"));
            treeArr.put(node);
            uploaded++;

            if (fullRemotePath.startsWith(".github/")) {
                log("   [Workflow] " + fullRemotePath);
            } else if (uploaded % 20 == 0) {
                log("   Đã đẩy/ghi đè " + uploaded + "/" + entries.size() + " file...");
            }
        }

        // Remove stale files inside the pushed target directory (or entire repo when cleanRemote is empty) so overwrite is exact
        try {
            String recTreeStr = apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees/" + baseTreeSha + "?recursive=1", token, null);
            JSONArray existingItems = new JSONObject(recTreeStr).optJSONArray("tree");
            if (existingItems != null) {
                String scopePrefix = cleanRemote.isEmpty() ? "" : (cleanRemote + "/");
                for (int i = 0; i < existingItems.length(); i++) {
                    JSONObject ex = existingItems.getJSONObject(i);
                    if (!"blob".equals(ex.optString("type", ""))) continue;
                    String exPath = ex.optString("path", "");
                    boolean inScope = scopePrefix.isEmpty() || exPath.startsWith(scopePrefix);
                    if (inScope && !newPaths.contains(exPath)) {
                        JSONObject delNode = new JSONObject();
                        delNode.put("path", exPath);
                        delNode.put("mode", "100644");
                        delNode.put("type", "blob");
                        delNode.put("sha", JSONObject.NULL);
                        treeArr.put(delNode);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        JSONObject treeReq = new JSONObject();
        treeReq.put("base_tree", baseTreeSha);
        treeReq.put("tree", treeArr);
        JSONObject treeRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/trees", token, treeReq.toString()));
        String newTreeSha = treeRes.getString("sha");

        JSONObject commitReq = new JSONObject();
        commitReq.put("message", "Overwrite " + (cleanRemote.isEmpty() ? "repo" : cleanRemote) + " (" + uploaded + " files)");
        commitReq.put("tree", newTreeSha);
        commitReq.put("parents", new JSONArray().put(baseCommitSha));
        JSONObject commitRes = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/git/commits", token, commitReq.toString()));
        String newCommitSha = commitRes.getString("sha");

        JSONObject patchBody = new JSONObject();
        patchBody.put("sha", newCommitSha);
        patchBody.put("force", true);
        apiRequest("PATCH", "https://api.github.com/repos/" + owner + "/" + repo + "/git/refs/heads/" + URLEncoder.encode(branch, "UTF-8"), token, patchBody.toString());

        log("Đã ghi đè trọn vẹn " + uploaded + " file lên '" + owner + "/" + repo + "' (" + branch + ") | Commit: " + newCommitSha.substring(0, 7));
        return newCommitSha;
    }

    private String actionPushSource(boolean unusedFlag) throws Exception {
        String token = requireToken();
        TargetInfo target = parseTarget(etRemoteTarget.getText().toString());
        applyTargetToInputs(target);
        String[] orp = requireOwnerRepo(token);
        String owner = orp[0];
        String repo = orp[1];
        String branch = etBranch.getText().toString().trim();
        if (branch.isEmpty()) branch = "main";

        boolean[] isDirOrZip = new boolean[1];
        List<SourceEntry> entries = collectSourceEntries(isDirOrZip);

        if (isDirOrZip[0] || entries.size() > 1) {
            if (target.isFile) {
                throw new Exception("Nguồn nhiều file/thư mục nhưng đích lại trỏ tới 1 file đơn.");
            }
            return pushTreeToGitHub(token, owner, repo, branch, target.path, entries);
        }

        SourceEntry single = entries.get(0);
        String remotePath;
        if (target.path.isEmpty()) {
            remotePath = single.relPath;
        } else if (target.isFile) {
            remotePath = target.path;
        } else if (target.isDirectory || !target.path.contains(".")) {
            remotePath = target.path + "/" + single.relPath;
        } else {
            remotePath = target.path;
        }

        String encodedPath = URLEncoder.encode(remotePath, "UTF-8").replace("+", "%20").replace("%2F", "/");
        String getUrl = "https://api.github.com/repos/" + owner + "/" + repo + "/contents/" + encodedPath + "?ref=" + URLEncoder.encode(branch, "UTF-8");

        String existingSha = null;
        try {
            JSONObject existingObj = new JSONObject(apiRequest("GET", getUrl, token, null));
            existingSha = existingObj.optString("sha", null);
        } catch (Exception ignored) {
        }

        JSONObject putBody = new JSONObject();
        putBody.put("message", "Overwrite " + remotePath);
        putBody.put("content", Base64.encodeToString(single.bytes, Base64.NO_WRAP));
        putBody.put("branch", branch);
        if (existingSha != null && !existingSha.isEmpty()) {
            putBody.put("sha", existingSha);
        }

        String putUrl = "https://api.github.com/repos/" + owner + "/" + repo + "/contents/" + encodedPath;
        JSONObject putRes = new JSONObject(apiRequest("PUT", putUrl, token, putBody.toString()));
        JSONObject commitObj = putRes.optJSONObject("commit");
        String sha = commitObj != null ? commitObj.optString("sha", "") : "";
        log("Đã đẩy/ghi đè file -> " + remotePath + (sha.isEmpty() ? "" : " (" + sha.substring(0, Math.min(7, sha.length())) + ")"));
        return sha;
    }

    private void actionCheckUser() throws Exception {
        String token = requireToken();
        JSONObject user = new JSONObject(apiRequest("GET", "https://api.github.com/user", token, null));
        String login = user.optString("login", "");
        runOnUiThread(() -> etOwner.setText(login));
        savePrefs();
        log("User hợp lệ: " + login);
    }

    private void promptCreateRepo() {
        String repoName = etRepo.getText().toString().trim();
        if (repoName.isEmpty()) {
            log("LỖI: Vui lòng nhập Tên Repository mới.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Chọn chế độ Repository")
                .setMessage("Tạo '" + repoName + "' dưới dạng Công khai (Public) hay Không công khai (Private)?")
                .setPositiveButton("Public", (d, w) -> runAsync(() -> actionCreateRepo(false)))
                .setNegativeButton("Private", (d, w) -> runAsync(() -> actionCreateRepo(true)))
                .setNeutralButton("Hủy", null)
                .show();
    }

    private void actionCreateRepo(boolean isPrivate) throws Exception {
        String token = requireToken();
        String repoName = etRepo.getText().toString().trim();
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
        savePrefs();
        log("Đã tạo repo: " + res.optString("full_name", repoName) + " (" + (isPrivate ? "Private" : "Public") + ")");
    }

    private void actionRepoInfo() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject info = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1], token, null));
        log("Repo: " + info.optString("full_name") + " | Branch: " + info.optString("default_branch") + " | Private: " + info.optBoolean("private"));
    }

    private void actionOpenWeb() {
        String owner = etOwner.getText().toString().trim();
        String repo = etRepo.getText().toString().trim();
        if (owner.isEmpty() || repo.isEmpty()) return;
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/" + owner + "/" + repo)));
    }

    private void confirmDeleteRepo() {
        String owner = etOwner.getText().toString().trim();
        String repo = etRepo.getText().toString().trim();
        if (owner.isEmpty() || repo.isEmpty()) {
            log("LỖI: Thiếu Owner hoặc Repo.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Xác nhận xóa Repo")
                .setMessage("Xóa vĩnh viễn '" + owner + "/" + repo + "'?")
                .setPositiveButton("Xóa", (d, w) -> runAsync(this::actionDeleteRepo))
                .setNegativeButton("Hủy", null)
                .show();
    }

    private void actionDeleteRepo() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        apiRequest("DELETE", "https://api.github.com/repos/" + orp[0] + "/" + orp[1], token, null);
        log("Đã xóa repository " + orp[0] + "/" + orp[1]);
    }

    private Date triggerFirstWorkflow(String token, String owner, String repo, String branch) throws Exception {
        JSONObject wfRoot = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/workflows", token, null));
        JSONArray wfs = wfRoot.optJSONArray("workflows");
        if (wfs == null || wfs.length() == 0) {
            throw new Exception("Repository chưa có workflow nào.");
        }
        JSONObject wf = wfs.getJSONObject(0);
        long wfId = wf.getLong("id");
        String wfName = wf.optString("name", String.valueOf(wfId));

        Date dispatchedAt = new Date();
        JSONObject body = new JSONObject();
        body.put("ref", branch);
        apiRequest("POST", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/workflows/" + wfId + "/dispatches", token, body.toString());
        log("Đã gửi chạy workflow '" + wfName + "' trên nhánh '" + branch + "'.");
        return dispatchedAt;
    }

    private void actionRunWorkflow() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String branch = etBranch.getText().toString().trim().isEmpty() ? "main" : etBranch.getText().toString().trim();
        triggerFirstWorkflow(token, orp[0], orp[1], branch);
    }

    private void actionStatus() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject root = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1] + "/actions/runs?per_page=1", token, null));
        JSONArray runs = root.optJSONArray("workflow_runs");
        if (runs == null || runs.length() == 0) {
            log("Chưa có lượt chạy Actions nào.");
            return;
        }
        JSONObject r = runs.getJSONObject(0);
        log("Run #" + r.optLong("id") + " | Status: " + r.optString("status") + " | Conclusion: " + r.optString("conclusion"));
    }

    private long waitRunByHeadShaOrBranch(String token, String owner, String repo, String headSha, String branch, Date afterUtc) throws Exception {
        while (true) {
            Thread.sleep(8000);
            String url = (headSha != null && !headSha.isEmpty())
                    ? "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs?head_sha=" + headSha
                    : "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs?branch=" + URLEncoder.encode(branch, "UTF-8") + "&per_page=5";
            JSONObject root = new JSONObject(apiRequest("GET", url, token, null));
            JSONArray runs = root.optJSONArray("workflow_runs");
            if (runs == null || runs.length() == 0) {
                log("   Đang đợi GitHub Actions nhận run...");
                continue;
            }
            JSONObject latest = runs.getJSONObject(0);
            long runId = latest.optLong("id");
            String status = latest.optString("status", "");
            String conclusion = latest.optString("conclusion", "");
            log("   Run #" + runId + " - Status: " + status + (conclusion.isEmpty() ? "" : " (" + conclusion + ")"));

            if ("completed".equals(status)) {
                if (!"success".equals(conclusion)) {
                    throw new Exception("Workflow kết thúc với trạng thái: " + conclusion);
                }
                return runId;
            }
        }
    }

    private void saveFileToDownloads(String subFolder, String fileName, byte[] data, List<String> savedPaths) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String relPath = Environment.DIRECTORY_DOWNLOADS + "/" + subFolder;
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
                throw new Exception("MediaStore không tạo được file: " + relPath + "/" + fileName);
            }
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("Không mở được luồng ghi MediaStore cho " + fileName);
                os.write(data);
                os.flush();
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, values, null, null);
            savedPaths.add("Download/" + subFolder + "/" + fileName);
        } else {
            File baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File outDir = new File(baseDir, subFolder);
            if (!outDir.exists() && !outDir.mkdirs()) {
                throw new Exception("Không tạo được thư mục: " + outDir.getAbsolutePath());
            }
            File targetFile = new File(outDir, fileName);
            try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                fos.write(data);
                fos.flush();
            }
            savedPaths.add(targetFile.getAbsolutePath());
        }
    }

    private void downloadArtifactForRun(String token, String owner, String repo, long runId) throws Exception {
        JSONObject artRoot = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs/" + runId + "/artifacts", token, null));
        JSONArray arts = artRoot.optJSONArray("artifacts");
        if (arts == null || arts.length() == 0) {
            throw new Exception("Không có Artifact nào cho Run #" + runId);
        }
        JSONObject first = arts.getJSONObject(0);
        String artName = first.optString("name", "artifact");
        String dlUrl = first.optString("archive_download_url", "");
        byte[] zipBytes = downloadBytes(dlUrl, token);

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String subFolder = "APK_Output/Build_" + stamp;
        List<String> savedPaths = new ArrayList<>();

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
                    saveFileToDownloads(subFolder, safeName, fileBytes, savedPaths);
                }
                zis.closeEntry();
            }
        }
        if (savedPaths.isEmpty()) {
            throw new Exception("Gói Artifact rỗng, không có file bên trong.");
        }
        log("Đã tải & giải nén '" + artName + "' (" + savedPaths.size() + " file):");
        for (String p : savedPaths) {
            log("   -> " + p);
        }
    }

    private void actionDownloadLatestArtifact() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        JSONObject root = new JSONObject(apiRequest("GET", "https://api.github.com/repos/" + orp[0] + "/" + orp[1] + "/actions/runs?per_page=1", token, null));
        JSONArray runs = root.optJSONArray("workflow_runs");
        if (runs == null || runs.length() == 0) throw new Exception("Không có run nào.");
        long runId = runs.getJSONObject(0).optLong("id");
        downloadArtifactForRun(token, orp[0], orp[1], runId);
    }

    private void actionListAllRepos() throws Exception {
        String token = requireToken();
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
        log("=== DANH SÁCH TẤT CẢ REPOSITORY (" + all.size() + ") ===");
        int idx = 1;
        for (JSONObject r : all) {
            String fullName = r.optString("full_name", "");
            boolean isPriv = r.optBoolean("private", false);
            String defBranch = r.optString("default_branch", "main");
            String lang = r.optString("language", "");
            if (lang == null || lang.isEmpty() || "null".equalsIgnoreCase(lang)) lang = "-";
            String updated = r.optString("updated_at", "");
            if (updated.length() >= 10) updated = updated.substring(0, 10);
            String htmlUrl = r.optString("html_url", "");
            log(idx + ". " + fullName + " [" + (isPriv ? "Private" : "Public") + "] | Branch: " + defBranch + " | Lang: " + lang + " | Cập nhật: " + updated);
            log("   URL: " + htmlUrl);
            idx++;
        }
    }

    private void actionCreateRelease() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String tag = etTag.getText().toString().trim().isEmpty() ? "v1.0.0" : etTag.getText().toString().trim();
        JSONObject body = new JSONObject();
        body.put("tag_name", tag);
        body.put("name", "Release " + tag);
        body.put("body", "Automated build " + tag);
        body.put("draft", false);
        body.put("prerelease", false);
        JSONObject res = new JSONObject(apiRequest("POST", "https://api.github.com/repos/" + orp[0] + "/" + orp[1] + "/releases", token, body.toString()));
        log("Đã tạo Release: " + res.optString("html_url", tag));
    }

    private void actionBuildFromRepo() throws Exception {
        String token = requireToken();
        String[] orp = requireOwnerRepo(token);
        String branch = etBranch.getText().toString().trim().isEmpty() ? "main" : etBranch.getText().toString().trim();
        log("Bước 1/3: Kích hoạt workflow trên " + orp[0] + "/" + orp[1] + " (" + branch + ")...");
        Date dispatchedAt = triggerFirstWorkflow(token, orp[0], orp[1], branch);
        log("Bước 2/3: Đợi build APK...");
        long runId = waitRunByHeadShaOrBranch(token, orp[0], orp[1], null, branch, dispatchedAt);
        log("Bước 3/3: Tải & giải nén Artifact...");
        downloadArtifactForRun(token, orp[0], orp[1], runId);
    }

    private void actionFullFlow() throws Exception {
        String token = requireToken();
        TargetInfo target = parseTarget(etRemoteTarget.getText().toString());
        applyTargetToInputs(target);
        String[] orp = requireOwnerRepo(token);
        String branch = etBranch.getText().toString().trim().isEmpty() ? "main" : etBranch.getText().toString().trim();

        log("Bước 1/3: Đẩy/ghi đè code lên GitHub...");
        String headSha = actionPushSource(false);
        log("Bước 2/3: Đợi GitHub Actions build APK...");
        long runId = waitRunByHeadShaOrBranch(token, orp[0], orp[1], headSha, branch, new Date());
        log("Bước 3/3: Tải & giải nén Artifact...");
        downloadArtifactForRun(token, orp[0], orp[1], runId);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
