package local.snotes.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextWatcher;
import android.text.Editable;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.BitmapFactory;
import android.view.ViewGroup;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.text.TextUtils;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.webkit.*;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private boolean dark;
    private int paper, ink, muted, surface, chip, accent, onAccent, outline;
    private static final String VIEWER = "https://notes-reader.invalid";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService readerWorker = Executors.newSingleThreadExecutor();
    private GoogleAuthorization google;
    private Library library;
    private GridView libraryGrid;
    private ProgressBar syncBar;
    private TextView syncStatus;
    private boolean syncing;
    private String progressText = "";
    private int progressPercent = -1;
    private boolean progressActive;
    private final Set<Uri> pending = new LinkedHashSet<>();
    private final Map<Uri, String> approved = new LinkedHashMap<>();
    private boolean pickingFolder;
    private String folderFilter;
    private String query = "";
    private LinearLayout folderTabs;
    private TextView emptyLibrary;
    private SharedPreferences prefs;
    private LinearLayout root;
    private WebView reader;
    private int screen;
    private boolean subpage;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("cloud", MODE_PRIVATE);
        applyColors();
        google = new GoogleAuthorization(this);
        if (saved != null) google.restoreAccount(saved.getString("pending-google-account"));
        if (saved == null) acceptShare(getIntent());
        home();
    }

    private void applyColors() {
        int theme = prefs.getInt("theme", 0);
        setTheme(theme == 2 || (theme == 0 && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES) ? android.R.style.Theme_Material_NoActionBar : R.style.NotesTheme);
        dark = theme == 2 || theme == 0 && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        paper = dark ? 0xff14141d : 0xfff9f8ff;
        ink = dark ? 0xffe5e3f0 : 0xff191b27;
        muted = dark ? 0xffc2c2d6 : 0xff56596e;
        surface = dark ? 0xff22232f : 0xfff0effb;
        chip = dark ? 0xff32365a : 0xffe4e4fc;
        accent = dark ? 0xffc1c4ff : 0xff52599b;
        onAccent = dark ? 0xff232a60 : 0xffffffff;
        outline = dark ? 0xff55566b : 0xffc7c6da;
        getWindow().setStatusBarColor(paper);
        getWindow().setNavigationBarColor(paper);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 :
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        acceptShare(intent);
        home();
    }

    private void acceptShare(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction()) &&
                !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) return;
        ClipData clips = intent.getClipData();
        if (clips != null) for (int i = 0; i < clips.getItemCount(); i++) add(clips.getItemAt(i).getUri());
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null) for (Uri uri : uris) add(uri);
        } else {
            add(intent.getParcelableExtra(Intent.EXTRA_STREAM));
        }
    }

    private void add(Uri uri) {
        if (uri != null && "content".equals(uri.getScheme())) pending.add(uri);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int layout(String title, boolean nested) {
        closeReader();
        libraryGrid = null;
        subpage = nested;
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(paper);
        root.setPadding(dp(20), dp(16), dp(20), dp(10));
        root.setFitsSystemWindows(true);
        setContentView(root);
        root.setAlpha(.82f);
        root.animate().alpha(1f).setDuration(140).start();
        TextView heading = text(title, nested ? 26 : 34);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setPadding(0, dp(4), 0, dp(14));
        root.addView(heading);
        return ++screen;
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(ink);
        return view;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private Button button(String title, Runnable action) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setText(title);
        view.setTextColor(ink);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setPadding(dp(16), 0, dp(16), 0);
        buttonStyle(view, chip, ink, 24);
        view.setMinHeight(dp(48));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void buttonStyle(Button button, int fill, int foreground, int radius) {
        button.setTextColor(foreground);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x28ffffff : 0x22000000),
                background(fill, radius), null));
    }

    private void addSpaced(LinearLayout target, View view, int width, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, -2);
        params.bottomMargin = dp(bottom);
        target.addView(view, params);
    }

    private TextView supporting(String value) {
        TextView view = text(value, 14);
        view.setTextColor(muted);
        view.setPadding(0, dp(6), 0, dp(10));
        return view;
    }

    private EditText field(LinearLayout form, String title, String value, int type) {
        TextView label = text(title, 13);
        label.setTextColor(muted);
        addSpaced(form, label, -1, 5);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        field.setSingleLine();
        field.setText(value);
        field.setTextSize(16);
        field.setTextColor(ink);
        field.setInputType(InputType.TYPE_CLASS_TEXT | type);
        field.setPadding(dp(14), dp(9), dp(14), dp(9));
        field.setMinHeight(dp(54));
        GradientDrawable shape = background(surface, 12);
        shape.setStroke(dp(1), outline);
        field.setBackground(shape);
        addSpaced(form, field, -1, 14);
        return field;
    }

    private void preference(String title, String key, String[] options) {
        int selected = prefs.getInt(key, 0);
        Button choice = button(title + "   ·   " + options[selected], () ->
                new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(options, selected, (dialog, value) -> {
                    prefs.edit().putInt(key, value).apply();
                    dialog.dismiss();
                    applyColors();
                    settings();
                }).setNegativeButton("Cancel", null).show());
        choice.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        addSpaced(root, choice, -1, 8);
    }

    private void settings() {
        layout("Settings", true);
        LinearLayout page = root;
        ScrollView scroller = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        page.addView(scroller);
        scroller.addView(form);
        root = form;
        preference("Appearance", "theme", new String[]{"System", "Light", "Dark"});
        preference("Library layout", "list-layout", new String[]{"Grid", "Rows"});
        addSpaced(root, text("Account", 20), -1, 8);
        String account = prefs.getString("google-email", "");
        boolean drive = prefs.getBoolean("use-drive", false);
        TextView status = text(drive ? account : "Google Drive", 16);
        status.setPadding(dp(18), dp(15), dp(18), dp(15));
        status.setBackground(background(surface, 20));
        addSpaced(root, status, -1, 14);
        Button connect = button(drive ? "Change Google account" : "Connect Google Drive", () -> {
            try { google.choose(); }
            catch (Exception ex) { status.setText(message(ex)); }
        });
        buttonStyle(connect, accent, onAccent, 24);
        addSpaced(root, connect, -1, 8);
        if (!drive && prefs.contains("google-user")) {
            addSpaced(root, button("Open Google Drive library", () -> selectBackend(true)), -1, 8);
        }
        if (prefs.contains("user")) {
            addSpaced(root, button("Open Supabase library", () -> selectBackend(false)), -1, 8);
            if (drive) addSpaced(root, button("Copy notes from Supabase", this::migrate), -1, 8);
        } else {
            addSpaced(root, button("Use Supabase", this::supabaseSettings), -1, 8);
        }
        if (hasAccount()) addSpaced(root, button("Back to notes", this::home), -1, 8);
    }

    private void resetLibrary() {
        library = null;
        libraryGrid = null;
        folderFilter = null;
        query = "";
    }

    private void selectBackend(boolean drive) {
        if (syncing) {
            Toast.makeText(this, "Wait for the current sync to finish", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!prefs.edit().putBoolean("use-drive", drive).commit()) {
            Toast.makeText(this, "Could not save the account", Toast.LENGTH_SHORT).show();
            return;
        }
        resetLibrary();
        home();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pending-google-account", google.pendingAccount());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != GoogleAuthorization.CHOOSE && request != GoogleAuthorization.CONSENT) return;
        google.handle(request, result, data, (email, token, error) -> {
            if (error != null || email == null) {
                Toast.makeText(this, error == null ? "Select a Google account again" : message(error), Toast.LENGTH_LONG).show();
                return;
            }
            if (syncing) {
                Toast.makeText(this, "Wait for the current sync to finish", Toast.LENGTH_SHORT).show();
                return;
            }
            worker.execute(() -> {
                try {
                    String id = DriveStore.user(token).getString("permissionId");
                    if (id.isEmpty()) throw new IOException("Could not identify the Google Drive account");
                    google.remember(email, token);
                    if (!prefs.edit().putString("google-email", email).putString("google-user", id)
                            .putBoolean("use-drive", true).commit()) throw new IOException("Could not save the account");
                    runOnUiThread(() -> { if (!isDestroyed()) { resetLibrary(); home(); } });
                } catch (Exception ex) {
                    runOnUiThread(() -> { if (!isDestroyed()) Toast.makeText(this, message(ex), Toast.LENGTH_LONG).show(); });
                }
            });
        });
    }

    private void supabaseSettings() {
        int request = layout("Sign in", true);
        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(form);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        EditText project = field(form, "Supabase project URL", prefs.getString("project", ""),
                InputType.TYPE_TEXT_VARIATION_URI);
        EditText key = field(form, "Publishable key", prefs.getString("key", ""), InputType.TYPE_TEXT_VARIATION_URI);
        EditText email = field(form, "Email", "", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText password = field(form, "Password", "", InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextView status = supporting("");
        Button signIn = button("Sign in", () -> {
            String origin = project.getText().toString().trim().replaceAll("/+$", "");
            String apiKey = key.getText().toString().trim();
            String address = email.getText().toString().trim();
            String secret = password.getText().toString();
            if (!origin.matches("https://[a-z0-9]+\\.supabase\\.co") ||
                    !apiKey.matches("sb_publishable_[A-Za-z0-9_-]+") || address.isEmpty() || secret.isEmpty()) {
                status.setText("Enter the project URL, publishable key, email, and password.");
                return;
            }
            status.setText("Signing in…");
            worker.execute(() -> {
                try {
                    new Cloud(prefs, origin, apiKey).signIn(address, secret);
                    prefs.edit().putBoolean("use-drive", false).apply();
                    runOnUiThread(() -> { if (screen == request) { resetLibrary(); home(); } });
                } catch (Exception ex) {
                    runOnUiThread(() -> { if (screen == request) status.setText(message(ex)); });
                }
            });
        });
        buttonStyle(signIn, accent, onAccent, 24);
        addSpaced(form, signIn, -1, 4);
        form.addView(status);
        if (prefs.contains("user")) form.addView(button("Back to notes", this::home));
    }

    private boolean hasAccount() {
        return prefs.getBoolean("use-drive", false) ? prefs.contains("google-user") : prefs.contains("user");
    }

    private SyncStore store() {
        if (!prefs.getBoolean("use-drive", false)) return new Cloud(prefs);
        String email = prefs.getString("google-email", "");
        return new DriveStore(prefs.getString("google-user", ""), () -> google.accessToken(email));
    }

    private final class Library extends BaseAdapter {
        final SyncStore store;
        final File storage, queue, files, previews;
        final Map<String, String> notes = new LinkedHashMap<>();
        final List<String> keys = new ArrayList<>();

        Library(SyncStore store) throws Exception {
            this.store = store;
            storage = new File(getFilesDir(), store.account());
            queue = directory(storage, "pending");
            files = directory(storage, "downloaded");
            previews = new File(storage, "previews");
        }

        void replace(Map<String, String> entries) {
            notes.clear();
            notes.putAll(entries);
            if (folderFilter != null && !folderFilter.isEmpty() && !folders().contains(folderFilter)) folderFilter = null;
            filter();
            updateFolderTabs();
        }

        Set<String> folders() {
            Set<String> result = new TreeSet<>();
            for (String key : notes.keySet()) {
                String folder = Cloud.folderName(key);
                if (!folder.isEmpty()) result.add(folder);
            }
            return result;
        }

        void filter() {
            keys.clear();
            for (String key : notes.keySet()) {
                if (folderFilter != null && !Cloud.folderName(key).equals(folderFilter)) continue;
                if (!Cloud.title(key).toLowerCase(Locale.ROOT).contains(query)) continue;
                keys.add(key);
            }
            notifyDataSetChanged();
            if (libraryGrid != null && emptyLibrary != null) {
                String message = !query.isEmpty() ? "No notes match your search"
                        : folderFilter != null ? "No notes in this folder"
                        : "Share notes from Samsung Notes to start your library";
                emptyLibrary.setText(message);
                emptyLibrary.setVisibility(keys.isEmpty() ? View.VISIBLE : View.GONE);
            }
        }

        @Override public int getCount() { return keys.size(); }
        @Override public String getItem(int position) { return keys.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            NoteTile tile = recycled instanceof NoteTile ? (NoteTile) recycled : new NoteTile();
            String key = getItem(position);
            tile.bind(Cloud.title(key), Cloud.folderName(key), new File(previews, key));
            return tile;
        }
    }

    private void home() {
        if (!hasAccount()) { settings(); return; }
        if (libraryGrid != null) {
            chooseFolder();
            if (!approved.isEmpty()) sync(false);
            return;
        }
        layout("Your notes", false);
        TextView title = (TextView) root.getChildAt(0);
        root.removeView(title);
        title.setPadding(0, 0, 0, 0);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button account = button("Settings", this::settings);
        buttonStyle(account, surface, ink, 20);
        toolbar.addView(account);
        addSpaced(root, toolbar, -1, 12);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText search = new EditText(this);
        search.setSingleLine();
        search.setTextSize(15);
        search.setTextColor(ink);
        search.setHintTextColor(muted);
        search.setHint("Search notes");
        search.setText(query);
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setBackground(background(surface, 18));
        searchRow.addView(search, new LinearLayout.LayoutParams(0, dp(49), 1));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString().toLowerCase(Locale.ROOT).trim();
                if (library != null) library.filter();
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        Button syncButton = button("Sync", () -> sync(false));
        buttonStyle(syncButton, accent, onAccent, 20);
        LinearLayout.LayoutParams syncParams = new LinearLayout.LayoutParams(-2, dp(49));
        syncParams.leftMargin = dp(8);
        searchRow.addView(syncButton, syncParams);
        addSpaced(root, searchRow, -1, 8);
        root.setFocusableInTouchMode(true);
        root.requestFocus();

        HorizontalScrollView folders = new HorizontalScrollView(this);
        folders.setHorizontalScrollBarEnabled(false);
        folderTabs = new LinearLayout(this);
        folders.addView(folderTabs);
        addSpaced(root, folders, -1, 4);
        syncStatus = supporting("");
        root.addView(syncStatus);
        syncBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        syncBar.setProgressTintList(ColorStateList.valueOf(accent));
        root.addView(syncBar, new LinearLayout.LayoutParams(-1, dp(5)));
        emptyLibrary = supporting("");
        emptyLibrary.setGravity(Gravity.CENTER);
        emptyLibrary.setPadding(dp(16), dp(30), dp(16), dp(20));
        emptyLibrary.setVisibility(View.GONE);
        root.addView(emptyLibrary);
        GridView grid = new GridView(this);
        grid.setNumColumns(prefs.getInt("list-layout", 0) == 1 ? 1 : GridView.AUTO_FIT);
        grid.setColumnWidth(dp(145));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setPadding(0, dp(10), 0, 0);
        grid.setClipToPadding(false);
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        libraryGrid = grid;
        grid.setOnItemClickListener((parent, tile, position, id) -> {
            Library current = library;
            String key = current.getItem(position);
            String revision = current.notes.get(key);
            open(store(), current.files, current.queue, key, revision, !revision.isEmpty(), Cloud.title(key),
                    new File(current.previews, key));
        });
        if (library != null) {
            grid.setAdapter(library);
            library.filter();
            updateFolderTabs();
            showProgress();
            chooseFolder();
            if (!approved.isEmpty()) sync(false);
            return;
        }
        try {
            library = new Library(store());
            grid.setAdapter(library);
            updateFolderTabs();
            sync(false);
        } catch (Exception ex) { updateProgress(message(ex), -1, false); }
    }

    private void updateFolderTabs() {
        if (libraryGrid == null || folderTabs == null || library == null) return;
        folderTabs.removeAllViews();
        folderTab("All notes", null);
        if (!library.folders().isEmpty()) {
            folderTab("Unfiled", "");
            for (String name : library.folders()) folderTab(name, name);
        }
    }

    private void folderTab(String label, String filter) {
        Button tab = button(label, () -> {
            folderFilter = filter;
            library.filter();
            updateFolderTabs();
            libraryGrid.setSelection(0);
        });
        boolean selected = Objects.equals(folderFilter, filter);
        tab.setSelected(selected);
        buttonStyle(tab, selected ? chip : paper, selected ? ink : muted, 16);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(44));
        params.rightMargin = dp(3);
        folderTabs.addView(tab, params);
    }

    private void chooseFolder() {
        if (pickingFolder || pending.isEmpty() || library == null || libraryGrid == null) return;
        pickingFolder = true;
        Set<Uri> batch = new LinkedHashSet<>(pending);
        List<String> names = new ArrayList<>(library.folders());
        List<String> options = new ArrayList<>();
        options.add("Unfiled");
        options.addAll(names);
        options.add("+ New folder");
        int theme = dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
        AlertDialog.Builder builder = new AlertDialog.Builder(this, theme);
        LinearLayout contents = new LinearLayout(builder.getContext());
        contents.setOrientation(LinearLayout.VERTICAL);
        contents.setPadding(dp(22), dp(12), dp(22), dp(4));
        Spinner picker = new Spinner(builder.getContext());
        picker.setContentDescription("Destination folder");
        ArrayAdapter<String> adapter = new ArrayAdapter<>(builder.getContext(),
                android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        TextView destinationLabel = new TextView(builder.getContext());
        destinationLabel.setText("Save to folder");
        contents.addView(destinationLabel);
        contents.addView(picker, new LinearLayout.LayoutParams(-1, dp(54)));
        EditText name = new EditText(builder.getContext());
        name.setSingleLine();
        name.setHint("New folder name");
        name.setVisibility(View.GONE);
        contents.addView(name, new LinearLayout.LayoutParams(-1, -2));
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                name.setVisibility(position == options.size() - 1 ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        if (folderFilter != null && names.contains(folderFilter)) picker.setSelection(names.indexOf(folderFilter) + 1);
        AlertDialog dialog = builder.setTitle(batch.size() == 1 ? "Save shared note"
                        : "Save " + batch.size() + " shared notes")
                .setView(contents).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnDismissListener(ignored -> {
            pending.removeAll(batch);
            pickingFolder = false;
            chooseFolder();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int position = picker.getSelectedItemPosition();
            String folder = position <= 0 ? "" : position <= names.size() ? names.get(position - 1) : name.getText().toString().trim();
            if (position == options.size() - 1 && !Cloud.validFolder(folder)) {
                name.setError("Enter a short folder name without slashes");
                return;
            }
            for (Uri uri : batch) approved.put(uri, folder);
            folderFilter = null;
            if (library != null) {
                library.filter();
                updateFolderTabs();
            }
            dialog.dismiss();
            sync(false);
        });
    }

    private void migrate() {
        if (syncing) {
            Toast.makeText(this, "Wait for the current sync to finish", Toast.LENGTH_SHORT).show();
            return;
        }
        home();
        sync(true);
    }

    private void sync(boolean migrate) {
        if (syncing || library == null) return;
        syncing = true;
        Library target = library;
        Map<Uri, String> imports = new LinkedHashMap<>(approved);
        approved.clear();
        updateProgress(migrate ? "Checking Supabase notes…" : "Checking for changes…", -1, true);
        worker.execute(() -> {
            String failure = null;
            try {
                Map<String, String> entries = catalog(target);
                publish(target, entries);
                for (Map.Entry<Uri, String> entry : imports.entrySet()) {
                    try { stage(entry.getKey(), entry.getValue(), target.queue); }
                    catch (Exception ex) { if (failure == null) failure = message(ex); }
                }
                if (migrate) {
                    Cloud source = new Cloud(prefs);
                    JSONArray existing = target.store.list();
                    for (int i = 0; i < existing.length(); i++) {
                        JSONObject item = existing.getJSONObject(i);
                        entries.put(item.getString("name"), item.optString("updated_at"));
                    }
                    JSONArray old = source.list();
                    int total = old.length();
                    for (int i = 0; i < total; i++) {
                        String key = old.getJSONObject(i).getString("name");
                        if (!Cloud.validKey(key) || new File(target.queue, key).isFile()) continue;
                        // Existing Drive notes take precedence over the old library.
                        if (entries.containsKey(key) && !entries.get(key).isEmpty()) continue;
                        report("Copying from Supabase · " + (i + 1) + " of " + total, -1);
                        File temp = File.createTempFile("migration-", ".tmp", target.queue);
                        try {
                            source.download(key, temp);
                            install(temp, new File(target.queue, key));
                        } finally { temp.delete(); }
                    }
                }
                entries.putAll(localNotes(target.queue));
                publish(target, entries);
                File[] queued = target.queue.listFiles((dir, name) -> Cloud.validKey(name));
                if (queued != null) for (int i = 0; i < queued.length; i++) {
                    File file = queued[i];
                    String label = "Uploading " + (i + 1) + " of " + queued.length + " · " + Cloud.title(file.getName());
                    report(label, 0);
                    long size = file.length();
                    try {
                        target.store.upload(file.getName(), file, bytes -> report(label, (int) (bytes * 100 / size)));
                        install(file, new File(target.files, file.getName()));
                        new File(target.files, file.getName() + ".version").delete();
                    } catch (Exception ex) {
                        if (failure == null) failure = "Upload pending. " + message(ex);
                        break;
                    }
                }
                report("Refreshing library…", -1);
                JSONArray available = target.store.list();
                Map<String, String> refreshed = new LinkedHashMap<>();
                refreshed.putAll(localNotes(target.files, target.queue));
                for (int i = 0; i < available.length(); i++) {
                    JSONObject note = available.getJSONObject(i);
                    String key = note.getString("name");
                    if (Cloud.validKey(key)) refreshed.put(key, note.optString("updated_at"));
                }
                writeCatalog(target, refreshed);
                publish(target, refreshed);
            } catch (Exception ex) {
                if (failure == null) failure = message(ex);
            }
            String result = failure;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                syncing = false;
                updateProgress(result != null ? result : target.notes.isEmpty() ?
                        "" : "Sync complete", -1, false);
                if (library == target) {
                    chooseFolder();
                    if (!approved.isEmpty()) sync(false);
                }
            });
        });
    }

    private void publish(Library target, Map<String, String> entries) {
        Map<String, String> copy = new LinkedHashMap<>(entries);
        runOnUiThread(() -> {
            if (library == target && !isDestroyed()) {
                target.replace(copy);
                chooseFolder();
            }
        });
    }

    private void report(String text, int percent) {
        runOnUiThread(() -> { if (!isDestroyed()) updateProgress(text, percent, true); });
    }

    private void updateProgress(String text, int percent, boolean active) {
        progressText = text;
        progressPercent = percent;
        progressActive = active;
        showProgress();
    }

    private void showProgress() {
        if (libraryGrid == null) return;
        syncStatus.setText(progressPercent < 0 ? progressText : progressText + " · " + progressPercent + "%");
        syncStatus.setVisibility(progressText.isEmpty() ? View.GONE : View.VISIBLE);
        syncBar.setVisibility(progressActive ? View.VISIBLE : View.GONE);
        syncBar.setIndeterminate(progressPercent < 0);
        if (progressPercent >= 0) syncBar.setProgress(progressPercent);
    }

    private static Map<String, String> catalog(Library target) {
        Map<String, String> entries = localNotes(target.files, target.queue);
        try (InputStream input = new FileInputStream(new File(target.storage, "catalog.json"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Cloud.copy(input, out, 2L * 1024 * 1024);
            JSONObject data = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            Iterator<String> keys = data.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (Cloud.validKey(key)) entries.put(key, data.optString(key));
            }
        } catch (Exception ignored) { }
        return entries;
    }

    private static void writeCatalog(Library target, Map<String, String> entries) throws IOException {
        File temp = File.createTempFile("catalog-", ".tmp", target.storage);
        try {
            try (OutputStream output = new FileOutputStream(temp)) {
                output.write(new JSONObject(entries).toString().getBytes(StandardCharsets.UTF_8));
            }
            install(temp, new File(target.storage, "catalog.json"));
        } finally { temp.delete(); }
    }

    private static File directory(File root, String name) throws IOException {
        File dir = new File(root, name);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Could not open local storage");
        return dir;
    }

    private static Map<String, String> localNotes(File... folders) {
        Map<String, String> notes = new LinkedHashMap<>();
        for (File folder : folders) {
            String[] names = folder.list();
            if (names != null) for (String key : names) if (Cloud.validKey(key)) notes.put(key, "");
        }
        return notes;
    }

    private void stage(Uri uri, String folder, File queue) throws Exception {
        String name;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException("Could not read the shared file name");
            name = cursor.getString(0);
        }
        if (name == null || !Cloud.supportedName(name)) {
            throw new IOException("Share a PDF or Samsung Notes file (.sdocx)");
        }
        if (name.contains("/") || name.contains("\\")) throw new IOException("Invalid shared file name");
        String key = Cloud.noteKey(folder, name);
        if (!Cloud.validKey(key)) throw new IOException("The shared file name is too long");
        File temp = File.createTempFile("import-", ".tmp", queue);
        try {
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(temp)) {
                if (in == null) throw new IOException("Could not open the shared file");
                Cloud.copy(in, out, Cloud.LIMIT);
            }
            if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                try (android.graphics.pdf.PdfRenderer pdf = PdfPages.open(temp)) {
                    if (pdf.getPageCount() < 1) throw new IOException("PDF has no pages");
                }
            } else try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(temp)) {
                boolean hasPages = false;
                for (Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                    if (entries.nextElement().getName().endsWith(".page")) { hasPages = true; break; }
                }
                if (!hasPages) throw new IOException("The shared file has no Samsung Notes pages");
            }
            install(temp, new File(queue, key));
        } finally { temp.delete(); }
    }

    private void open(SyncStore cloud, File files, File queue, String key, String revision,
                      boolean online, String title, File thumbnail) {
        int request = layout(title, true);
        TextView heading = (TextView) root.getChildAt(0);
        root.removeView(heading);
        heading.setPadding(dp(11), 0, 0, 0);
        heading.setSingleLine(true);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("‹", this::home);
        back.setContentDescription("Back to library");
        back.setTextSize(26);
        back.setMinWidth(dp(48));
        back.setPadding(0, 0, 0, 0);
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        toolbar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        addSpaced(root, toolbar, -1, 9);
        TextView status = supporting("Opening note…");
        root.addView(status);
        boolean preferLocal = syncing;
        readerWorker.execute(() -> {
            File local = new File(files, key);
            File staged = new File(queue, key);
            try {
                if (staged.isFile()) local = staged;
                else if (online && !revision.isEmpty() && (!preferLocal || !local.isFile())) {
                    File marker = new File(files, key + ".version");
                    if (!local.isFile() || !revision.equals(readMarker(marker))) {
                        File temp = File.createTempFile("download-", ".tmp", files);
                        try {
                            cloud.download(key, temp);
                            install(temp, local);
                            try (OutputStream out = new FileOutputStream(marker)) {
                                out.write(revision.getBytes(StandardCharsets.UTF_8));
                            }
                        } catch (Exception ex) {
                            if (!local.isFile()) throw ex;
                            runOnUiThread(() -> { if (screen == request) status.setText("Showing a cached copy"); });
                        } finally { temp.delete(); }
                    }
                }
                if (!local.isFile()) throw new IOException("Connect to the internet to download this note");
                File note = local;
                runOnUiThread(() -> {
                    if (screen != request) return;
                    if ("Opening note…".contentEquals(status.getText())) status.setVisibility(android.view.View.GONE);
                    File promoted = new File(files, key);
                    render(note, thumbnail, promoted, Cloud.filename(key).toLowerCase(Locale.ROOT).endsWith(".pdf"));
                });
            } catch (Exception ex) {
                runOnUiThread(() -> { if (screen == request) status.setText(message(ex)); });
            }
        });
    }

    private static String readMarker(File marker) throws IOException {
        if (!marker.exists()) return "";
        try (InputStream input = new FileInputStream(marker)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Cloud.copy(input, out, 1024);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void install(File source, File target) throws IOException {
        if (!source.renameTo(target)) throw new IOException("Could not save the note");
    }

    private final class NoteTile extends LinearLayout {
        private final ImageView preview;
        private final TextView title;
        private final TextView placeholder;
        private final TextView section;

        NoteTile() {
            super(MainActivity.this);
            boolean row = prefs.getInt("list-layout", 0) == 1;
            setOrientation(row ? HORIZONTAL : VERTICAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(7), dp(7), dp(7), dp(10));
            setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x28ffffff : 0x22000000),
                    MainActivity.this.background(surface, 18), null));
            FrameLayout cover = new FrameLayout(MainActivity.this);
            cover.setBackground(MainActivity.this.background(chip, 12));
            cover.setClipToOutline(true);
            addView(cover, new LayoutParams(row ? dp(76) : -1, dp(row ? 72 : 158)));
            preview = new ImageView(MainActivity.this);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cover.addView(preview, new FrameLayout.LayoutParams(-1, -1));
            placeholder = text("▤", 33);
            placeholder.setTextColor(muted);
            placeholder.setGravity(Gravity.CENTER);
            placeholder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cover.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
            title = text("", 15);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setPadding(dp(4), dp(7), dp(4), 0);
            title.setLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout caption = new LinearLayout(MainActivity.this);
            caption.setOrientation(VERTICAL);
            if (row) caption.setPadding(dp(12), 0, 0, 0);
            addView(caption, row ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2));
            caption.addView(title, new LayoutParams(-1, -2));
            section = text("", 12);
            section.setSingleLine();
            section.setEllipsize(TextUtils.TruncateAt.END);
            section.setTextColor(muted);
            section.setPadding(dp(4), dp(3), dp(4), 0);
            caption.addView(section, new LayoutParams(-1, -2));
        }

        void bind(String name, String folder, File thumbnail) {
            title.setText(name);
            section.setText(folder);
            section.setVisibility(folder.isEmpty() ? View.GONE : View.VISIBLE);
            android.graphics.Bitmap bitmap = thumbnail.isFile() ? BitmapFactory.decodeFile(thumbnail.getPath()) : null;
            preview.setImageBitmap(bitmap);
            placeholder.setVisibility(bitmap == null ? View.VISIBLE : View.GONE);
        }
    }

    private void render(File note, File thumbnail, File promoted, boolean pdf) {
        reader = new WebView(this);
        reader.setBackgroundColor(paper);
        WebSettings settings = reader.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        BitmapFactory.Options thumbnailInfo = new BitmapFactory.Options();
        thumbnailInfo.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(thumbnail.getPath(), thumbnailInfo);
        final boolean needsPreview = thumbnailInfo.outHeight != 180 || thumbnail.lastModified() < note.lastModified();
        if (needsPreview) reader.addJavascriptInterface(new PreviewWriter(thumbnail), "NotePreview");
        reader.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (!"notes-reader.invalid".equals(url.getHost()) || !"https".equals(url.getScheme())
                        || !"GET".equals(request.getMethod())) return missing();
                String path = url.getPath();
                if (path == null) return missing();
                try {
                    if (pdf && (path.equals("/pdf-count") || path.startsWith("/pdf-page/"))) {
                        return PdfPages.response(note.isFile() ? note : promoted, path, thumbnail);
                    }
                    switch (path) {
                        case "/pdf.html": return asset("pdf.html", "text/html");
                        case "/pdf.js": return asset("pdf.js", "text/javascript");
                        case "/index.html": return asset("index.html", "text/html");
                        case "/reader.css": return asset("reader.css", "text/css");
                        case "/reader.js": return asset("reader.js", "text/javascript");
                        case "/sdocx.js": return asset("sdocx.js", "text/javascript");
                        case "/sdocx_bg.wasm": return asset("sdocx_bg.wasm", "application/wasm");
                        case "/note.sdocx":
                            InputStream input;
                            try { input = new FileInputStream(note); }
                            catch (FileNotFoundException ex) { input = new FileInputStream(promoted); }
                            return new WebResourceResponse("application/octet-stream", null, input);
                        default: return missing();
                    }
                } catch (IOException ex) { return missing(); }
            }
        });
        root.addView(reader, new LinearLayout.LayoutParams(-1, 0, 1));
        reader.loadUrl(VIEWER + (pdf ? "/pdf.html" : "/index.html") + "?appearance=" + (dark ? "dark" : "light")
                + "&preview=" + (needsPreview ? "1" : "0"));
    }

    public static final class PreviewWriter {
        private final File thumbnail;

        PreviewWriter(File thumbnail) { this.thumbnail = thumbnail; }

        @JavascriptInterface public void save(String jpeg) {
            String prefix = "data:image/jpeg;base64,";
            if (jpeg == null || jpeg.length() > 160000 || !jpeg.startsWith(prefix)) return;
            try {
                byte[] data = android.util.Base64.decode(jpeg.substring(prefix.length()), android.util.Base64.DEFAULT);
                File folder = thumbnail.getParentFile();
                if (!folder.mkdirs() && !folder.isDirectory()) return;
                File temp = File.createTempFile("preview-", ".tmp", folder);
                try {
                    try (OutputStream output = new FileOutputStream(temp)) { output.write(data); }
                    install(temp, thumbnail);
                } finally { temp.delete(); }
            } catch (IOException | IllegalArgumentException ignored) { }
        }
    }

    private WebResourceResponse asset(String filename, String mime) throws IOException {
        return new WebResourceResponse(mime, mime.startsWith("text/") ? "utf-8" : null,
                getAssets().open("reader/" + filename));
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private void closeReader() {
        if (reader == null) return;
        root.removeView(reader);
        reader.destroy();
        reader = null;
    }

    private static String message(Exception ex) {
        return ex.getMessage() == null ? "Could not complete the request" : ex.getMessage();
    }

    @Override public void onBackPressed() {
        if (subpage && hasAccount()) home();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        ++screen;
        closeReader();
        worker.shutdownNow();
        readerWorker.shutdownNow();
        super.onDestroy();
    }
}
