package org.fileterritory.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;

/** Remembers only extension/MIME and handler IDs, never file paths. */
final class FileAssociations {
    private static final String CHOOSER = "chooser";
    private static final String FORMATS = """
            3fr 3g2 3gp 7z aac aar ac3 adts aif aiff alac amr apk apng ar arw asf ass av1 avif avi awb azw azw3
            bak bat bin bmp bz2 cab cb7 cbr cbz cda cfg conf cpp cr2 cr3 csv cue dat db deb dng
            doc docm docx dot dotx ear eac3 epub exe flac flv gif glb gltf gz h heic heif htm html ico
            ics ini iso java jar jfif jpe jpeg jpg js json jsonl jxl key kml kmz kt log lrc lz
            lz4 lzma m2ts m3u m3u8 m4a m4b m4v md mht mid midi mk3d mka mkv mobi mov mp2 mp3
            mp4 mpeg mpg mts mxmf nef numbers odp ods odt oga ogg ogv opus orf pages pdf pef php plist
            png ppt pptm pptx ps psd py rar raw rpm rst rtf sh sql sqlite srt svg svgz tar tc tgz
            tif tiff toml ts tsv txt vcf vc vhd vhdx vob vtt war wav wave webm webp wma wmv xhtml xls
            xlsm xlsx xml xmf xpi xz yaml yml zip zipx zst
            """;
    private final Activity owner;
    private final SharedPreferences defaults;

    FileAssociations(Activity owner) {
        this.owner = owner;
        defaults = owner.getSharedPreferences("file_associations", 0);
    }

    boolean open(MainActivity.Entry entry) {
        String key = key(entry);
        String target = defaults.getString(key, null);
        if (target == null) return false;
        Intent intent = view(entry);
        if (!CHOOSER.equals(target)) {
            ComponentName component = ComponentName.unflattenFromString(target);
            if (component == null) return false;
            intent.setComponent(component);
        } else {
            intent = Intent.createChooser(intent, entry.name);
        }
        try {
            owner.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException unavailable) {
            defaults.edit().remove(key).apply();
            return false;
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    void choose(MainActivity.Entry entry) {
        choose(key(entry), view(entry));
    }

    void settings() {
        var extensions = new java.util.TreeSet<>(java.util.List.of(FORMATS.strip().split("\\s+")));
        defaults.getAll().keySet().stream().filter(key -> key.startsWith("ext:"))
                .map(key -> key.substring(4)).forEach(extensions::add);
        var formats = extensions.stream().map(extension -> "." + extension).toList();
        LinearLayout panel = new LinearLayout(owner);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(UiControls.dp(owner, 16), 0, UiControls.dp(owner, 16), 0);
        EditText search = new EditText(owner);
        search.setSingleLine();
        search.setSaveEnabled(false);
        search.setHint(R.string.association_search);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        panel.addView(search, new LinearLayout.LayoutParams(-1, -2));
        ListView list = new ListView(owner) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int ceiling = Math.min(UiControls.dp(owner, 440),
                        getResources().getDisplayMetrics().heightPixels * 2 / 5);
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED)
                    ceiling = Math.min(ceiling, MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(ceiling, MeasureSpec.AT_MOST));
            }
        };
        panel.addView(list, new LinearLayout.LayoutParams(-1, -2));
        var options = new ArrayAdapter<>(owner, R.layout.menu_action, new ArrayList<>(formats));
        list.setAdapter(options);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(owner).setTitle(R.string.association_settings)
                .setView(panel).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.association_add_extension, (d, which) -> enterExtension()).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        list.setOnItemClickListener((parent, row, position, id) -> {
            String extension = options.getItem(position);
            if (extension == null) return;
            dialog.dismiss();
            chooseExtension(extension.substring(1));
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                String query = value.toString().strip().toLowerCase(Locale.ROOT);
                options.setNotifyOnChange(false);
                options.clear();
                for (String format : formats) if (format.contains(query)) options.add(format);
                options.notifyDataSetChanged();
                list.setSelection(0);
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        dialog.show();
    }

    private void enterExtension() {
        EditText input = new EditText(owner);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.association_extension_hint);
        AlertDialog dialog = new CaptureProtection.DialogBuilder(owner).setTitle(R.string.association_add_extension)
                .setView(input).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String extension = input.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            if (extension.startsWith(".")) extension = extension.substring(1);
            if (!extension.matches("[\\p{L}\\p{N}_+-]{1,80}")) {
                input.setError(owner.getString(R.string.association_invalid_extension));
                return;
            }
            dialog.dismiss();
            chooseExtension(extension);
        });
    }

    private void chooseExtension(String extension) {
        String name = "file." + extension;
        Uri sample = Uri.parse("content://" + owner.getPackageName() + ".local")
                .buildUpon().appendPath(name).build();
        choose("ext:" + extension, view(sample, FileTypes.mime(name, null)));
    }

    private void choose(String key, Intent intent) {
        String current = defaults.getString(key, "");
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<String> handlers = new ArrayList<>();
        labels.add(owner.getString(R.string.association_default));
        handlers.add("");
        labels.add(owner.getString(R.string.association_chooser));
        handlers.add(CHOOSER);

        PackageManager manager = owner.getPackageManager();
        var available = new ArrayList<>(manager.queryIntentActivities(intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY)));
        available.sort(Comparator.comparing(info -> info.loadLabel(manager).toString(),
                String.CASE_INSENSITIVE_ORDER));
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (var info : available) {
            if (info.activityInfo == null || !info.activityInfo.exported
                    || info.activityInfo.packageName.equals(owner.getPackageName())) continue;
            ComponentName app = new ComponentName(info.activityInfo.packageName, info.activityInfo.name);
            unique.putIfAbsent(app.flattenToString(), info.loadLabel(manager).toString());
        }
        unique.forEach((component, label) -> {
            handlers.add(component);
            labels.add(label);
        });
        String format = key.startsWith("ext:") ? "." + key.substring(4) : key.substring(5);
        new CaptureProtection.DialogBuilder(owner).setTitle(owner.getString(R.string.association_title_format, format))
                .setSingleChoiceItems(labels.toArray(new String[0]), handlers.indexOf(current), (dialog, index) -> {
                    String handler = handlers.get(index);
                    if (handler.isEmpty()) defaults.edit().remove(key).apply();
                    else defaults.edit().putString(key, handler).apply();
                    dialog.dismiss();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private static String key(MainActivity.Entry entry) {
        String extension = FileTypes.extension(entry.name);
        if (!extension.isEmpty() && extension.length() <= 80) return "ext:" + extension;
        return "mime:" + java.util.Objects.toString(entry.mime, "*/*");
    }

    private static Intent view(MainActivity.Entry entry) {
        return view(entry.uri, FileTypes.mime(entry.name, entry.mime));
    }

    static Intent view(Uri uri, String mime) {
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri,
                        "application/octet-stream".equals(mime) ? "*/*" : mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }
}
