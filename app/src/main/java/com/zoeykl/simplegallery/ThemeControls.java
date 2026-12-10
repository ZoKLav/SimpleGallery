package com.zoeykl.simplegallery;

import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.view.ViewGroup;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** SimpleFiles' palette controls backed by Gallery's independent preferences. */
final class ThemeControls extends LinearLayout {
  private final Appearance theme;
  private final SharedPreferences prefs;
  private final Runnable changed;

  ThemeControls(Context context, Appearance theme, Runnable changed) {
    super(context);
    this.theme = theme;
    this.prefs = theme.prefs;
    this.changed = changed;
    setOrientation(VERTICAL);
    section("Appearance");
    toggle(
        "Dark mode",
        prefs.getBoolean("dark", true),
        v -> {
          prefs.edit().putBoolean("dark", v).apply();
          changed.run();
        });
    row("Dark mode preset", theme.presetLabel(true), () -> choosePalette(true));
    row("Light mode preset", theme.presetLabel(false), () -> choosePalette(false));
    if (theme.dark) grayBrightness();
    colorRow("Accent and selection", "accent");
    colorRow("Folder icons", "folderColor");
    colorRow("File icons", "fileColor");
    colorRow("Toolbar icons", "toolbarColor");
    colorRow("Page background (current mode)", "background");
    colorRow("Panels and rows (current mode)", "surface");
    colorRow("Text (current mode)", "text");
    row(
        "Reset appearance",
        "Restore default colors and remove saved custom colors",
        () ->
            new AppearanceDialog.Builder(getContext())
                .setTitle("Reset appearance?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                    "Reset",
                    (d, w) -> {
                      theme.reset();
                      changed.run();
                    })
                .show());

  }

  private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

  private TextView label(String value, int size) {
    TextView t = new TextView(getContext());
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(theme.color("text"));
    return t;
  }

  private void choosePalette(boolean darkMode) {
    Appearance.Palette[] presets = theme.presets(darkMode);
    String[] labels = new String[presets.length + 1];
    String active = theme.selected(darkMode);
    int at = presets.length;
    for (int i = 0; i < presets.length; i++) {
      labels[i] = presets[i].label;
      if (active.equals(presets[i].id)) at = i;
    }
    labels[presets.length] = "Custom colors";
    new AppearanceDialog.Builder(getContext())
        .setTitle(darkMode ? "Dark mode preset" : "Light mode preset")
        .setSingleChoiceItems(labels, at, (dialog, choice) -> {
          theme.selectPreset(darkMode, choice == presets.length ? "custom" : presets[choice].id);
          dialog.dismiss();
          changed.run();
        })
        .setNegativeButton("Cancel", null).show();
  }

  /** One slider sets neutral gray page/panel colors; individual color editors can override them. */
  private void grayBrightness() {
    row(
        "Dark mode gray brightness",
        "0 = black · 100 = white. Sets dark page and panel shades; text contrast follows"
            + " automatically.",
        () -> {});
    SeekBar slider = new SeekBar(getContext());
    slider.setMax(100);
    slider.setContentDescription("Dark mode gray brightness");
    slider.setProgress(prefs.getInt("darkGray", 9));
    addView(slider, new LinearLayout.LayoutParams(-1, dp(48)));
    TextView value = label(slider.getProgress() + "%", 12);
    addView(value);
    slider.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar bar) {}

          public void onProgressChanged(SeekBar bar, int progress, boolean user) {
            value.setText(progress + "%");
            if (user) {
              int gray = Math.round(progress * 255f / 100f);
              int panel = Math.min(255, gray + 12);
              theme.editCustom(true)
                  .putInt("darkGray", progress)
                  .putInt("background_dark", Color.rgb(gray, gray, gray))
                  .putInt("surface_dark", Color.rgb(panel, panel, panel))
                  .putInt("text_dark", gray >= 118 ? 0xff161616 : 0xfff3f3f3)
                  .apply();
            }
          }

          public void onStopTrackingTouch(SeekBar bar) {
            changed.run();
          }
        });
  }

  private void section(String name) {
    TextView t = label(name, 14);
    t.setTypeface(null, 1);
    t.setTextColor(theme.color("accent"));
    t.setPadding(0, dp(22), 0, dp(10));
    addView(t);
  }

  private LinearLayout row(String name, String detail, Runnable action) {
    LinearLayout r = new LinearLayout(getContext());
    r.setGravity(Gravity.CENTER_VERTICAL);
    r.setPadding(dp(12), dp(14), dp(12), dp(14));
    r.setBackgroundColor(theme.color("surface"));
    LinearLayout col = new LinearLayout(getContext());
    col.setOrientation(1);
    r.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
    TextView title = label(name, 16);
    col.addView(title);
    if (detail != null) {
      TextView sub = label(detail, 12);
      sub.setTextColor(theme.muted());
      sub.setPadding(0, dp(4), 0, 0);
      col.addView(sub);
    }
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.bottomMargin = dp(1);
    addView(r, lp);
    r.setOnClickListener(v -> action.run());
    return r;
  }

  private interface ToggleAction {
    void set(boolean value);
  }

  private void toggle(String name, boolean value, ToggleAction action) {
    Switch sw = new Switch(getContext());
    sw.setChecked(value);
    sw.setContentDescription(name);
    LinearLayout r = row(name, null, () -> sw.setChecked(!sw.isChecked()));
    r.addView(sw);
    sw.setOnCheckedChangeListener((b, v) -> action.set(v));
  }

  private void colorRow(String title, String role) {
    LinearLayout r =
        row(
            title,
            String.format(Locale.ROOT, "#%06X", theme.color(role) & 0xffffff),
            () -> pickColor(title, role));
    View swatch = new View(getContext());
    swatch.setBackgroundColor(theme.color(role));
    r.addView(swatch, new LinearLayout.LayoutParams(dp(36), dp(36)));
  }

  /** RGB sliders, hex entry and palette swatches edit one pending color until Apply is pressed. */
  private void pickColor(String title, String role) {
    LinearLayout layout = new LinearLayout(getContext());
    layout.setOrientation(1);
    layout.setPadding(dp(20), dp(12), dp(20), dp(8));
    View preview = new View(getContext());
    layout.addView(preview, new LinearLayout.LayoutParams(-1, dp(48)));
    EditText hex = new EditText(getContext());
    hex.setSingleLine(true);
    hex.setHint("#RRGGBB");
    layout.addView(hex);
    SeekBar[] sliders = new SeekBar[3];
    boolean[] updating = {false};
    int[] value = {theme.color(role)};
    for (int i = 0; i < 3; i++) {
      TextView label = label(new String[] {"Red", "Green", "Blue"}[i], 12);
      layout.addView(label);
      sliders[i] = new SeekBar(getContext());
      sliders[i].setMax(255);
      layout.addView(sliders[i]);
    }
    Runnable sync =
        () -> {
          updating[0] = true;
          preview.setBackgroundColor(value[0]);
          hex.setText(String.format(Locale.ROOT, "#%06X", value[0] & 0xffffff));
          sliders[0].setProgress(Color.red(value[0]));
          sliders[1].setProgress(Color.green(value[0]));
          sliders[2].setProgress(Color.blue(value[0]));
          updating[0] = false;
        };
    for (SeekBar slider : sliders)
      slider.setOnSeekBarChangeListener(
          new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) {}

            public void onStopTrackingTouch(SeekBar s) {}

            public void onProgressChanged(SeekBar s, int progress, boolean user) {
              if (user && !updating[0]) {
                value[0] =
                    Color.rgb(
                        sliders[0].getProgress(),
                        sliders[1].getProgress(),
                        sliders[2].getProgress());
                sync.run();
              }
            }
          });
    hex.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

          public void onTextChanged(CharSequence s, int start, int before, int count) {
            if (updating[0] || !s.toString().matches("#?[0-9a-fA-F]{6}")) return;
            value[0] = Color.parseColor(s.charAt(0) == '#' ? s.toString() : "#" + s);
            updating[0] = true;
            preview.setBackgroundColor(value[0]);
            sliders[0].setProgress(Color.red(value[0]));
            sliders[1].setProgress(Color.green(value[0]));
            sliders[2].setProgress(Color.blue(value[0]));
            updating[0] = false;
          }

          public void afterTextChanged(Editable e) {}
        });
    TextView paletteLabel = label("Presets and saved custom colors", 12);
    layout.addView(paletteLabel);
    HorizontalScrollView paletteScroll = new HorizontalScrollView(getContext());
    LinearLayout palette = new LinearLayout(getContext());
    paletteScroll.addView(palette);
    layout.addView(paletteScroll);
    LinkedHashSet<String> colors =
        new LinkedHashSet<>(
            Arrays.asList(
                "#4169E1", "#008577", "#B23A48", "#8055A5", "#D07800", "#202124", "#FFFFFF"));
    ArrayList<String> saved =
        new ArrayList<>(prefs.getStringSet("customColors", Collections.emptySet()));
    Collections.sort(saved);
    colors.addAll(saved);
    for (String color : colors) {
      if (!color.matches("#[0-9a-fA-F]{6}")) continue;
      View swatch = new View(getContext());
      swatch.setBackgroundColor(Color.parseColor(color));
      swatch.setContentDescription(color);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
      lp.setMargins(dp(3), dp(8), dp(3), dp(8));
      palette.addView(swatch, lp);
      swatch.setOnClickListener(
          v -> {
            value[0] = Color.parseColor(color);
            sync.run();
          });
    }
    sync.run();
    ScrollView scroll = new ScrollView(getContext());
    scroll.addView(layout);
    AlertDialog dialog =
        new AppearanceDialog.Builder(getContext())
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setNeutralButton(
                "Default",
                (d, w) -> {
                  theme.resetRole(role);
                  changed.run();
                })
            .setPositiveButton("Apply and save", null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(-1)
                .setOnClickListener(
                    v -> {
                      if (!hex.getText().toString().matches("#?[0-9a-fA-F]{6}")) {
                        hex.setError("Enter six hexadecimal digits");
                        return;
                      }
                      Set<String> custom =
                          new HashSet<>(prefs.getStringSet("customColors", Collections.emptySet()));
                      custom.add(String.format(Locale.ROOT, "#%06X", value[0] & 0xffffff));
                      theme.editCustom(theme.dark)
                          .putInt(theme.key(role), value[0])
                          .putStringSet("customColors", custom)
                          .apply();
                      dialog.dismiss();
                      changed.run();
                    }));
    dialog.show();
  }
}

/** Apply the same page, panel and text palette to native dialogs, including scrolling list rows. */
final class AppearanceDialog {
  static final class Builder extends AlertDialog.Builder {
    private final Context context;

    Builder(Context context) {
      super(context);
      this.context = context;
    }

    @Override
    public AlertDialog create() {
      AlertDialog dialog = super.create();
      Appearance palette = new Appearance(context);
      dialog.getWindow().setBackgroundDrawable(new ColorDrawable(palette.color("surface")));
      View decor = dialog.getWindow().getDecorView();
      // Layout observation also catches list-choice rows as Android creates/recycles them.
      // It leaves caller-owned OnShow listeners free to validate names and color input.
      decor.getViewTreeObserver().addOnGlobalLayoutListener(() -> style(decor, palette));
      return dialog;
    }
  }

  private static void style(View view, Appearance palette) {
    if (view instanceof TextView) {
      TextView text = (TextView) view;
      if (text.getCurrentTextColor() != palette.color("text"))
        text.setTextColor(palette.color("text"));
      if (text instanceof EditText) ((EditText) text).setHintTextColor(palette.muted());
      if (view instanceof android.widget.CheckedTextView)
        ((android.widget.CheckedTextView) view)
            .setCheckMarkTintList(ColorStateList.valueOf(palette.color("accent")));
    }
    int id = view.getId();
    if (id != View.NO_ID) {
      try {
        String name = view.getResources().getResourceEntryName(id);
        if (name.equals("parentPanel")
            || name.equals("topPanel")
            || name.equals("contentPanel")
            || name.equals("buttonPanel")
            || name.equals("customPanel")) view.setBackgroundColor(palette.color("surface"));
      } catch (android.content.res.Resources.NotFoundException ignored) {
        /* App-generated IDs have no resource name. */
      }
    }
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) style(group.getChildAt(i), palette);
    }
  }
}
