package com.zoeykl.simplegallery;

import android.database.Cursor;
import android.net.Uri;
import java.util.Arrays;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/** Independent palette selection and custom overrides for light and dark mode. */
final class Appearance {
  private static final String[] ROLES = {
    "background", "surface", "text", "accent", "toolbarColor", "folderColor", "fileColor"
  };
  private static final Palette[] DARK = {
    new Palette("red", "Gallery red", 0xff101010, 0xff1c1c1c, 0xfff7f1f2, 0xffff5265, 0xffff5265, 0xffff5265, 0xffffa1ac),
    new Palette("graphite", "Graphite", 0xff121212, 0xff212121, 0xfff4f4f4, 0xffd3d3d3, 0xffededed, 0xffbdbdbd, 0xffdadada),
    new Palette("blue", "Midnight blue", 0xff131822, 0xff212a3a, 0xffeef3ff, 0xff91afff, 0xffb0c6ff, 0xffe0b861, 0xff96baff)
  };
  private static final Palette[] LIGHT = {
    new Palette("paper", "Paper", 0xfff4f5f7, 0xffffffff, 0xff20232a, 0xff4169e1, 0xff3157c4, 0xffa46e00, 0xff3c6594),
    new Palette("red", "Gallery red", 0xfffaf4f5, 0xfffffcfc, 0xff211618, 0xffad223c, 0xffa3243b, 0xffa3243b, 0xff95465a),
    new Palette("mono", "Monochrome", 0xffededed, 0xffffffff, 0xff1b1b1b, 0xff444444, 0xff333333, 0xff545454, 0xff606060)
  };

  final SharedPreferences prefs;
  final boolean dark;

  Appearance(Context context) {
    prefs = context.getSharedPreferences("prefs", 0);
    dark = prefs.getBoolean("dark", true);
  }

  int themeResource() { return dark ? R.style.AppTheme : R.style.AppThemeLight; }

  int color(String role) { return color(role, dark); }

  private int color(String role, boolean mode) {
    String preset = selected(mode);
    boolean custom = "custom".equals(preset);
    if (custom) preset = prefs.getString("custom_base" + suffix(mode), defaultPalette(mode).id);
    int index = 0;
    while (index < ROLES.length - 1 && !ROLES[index].equals(role)) index++;
    int fallback = find(mode, preset).colors[index];
    if (!custom) return fallback;
    if (prefs.contains(key(role, mode))) return prefs.getInt(key(role, mode), fallback);
    return isSharedLegacyRole(role) ? prefs.getInt(role, fallback) : fallback;
  }

  private boolean isSharedLegacyRole(String role) {
    return !role.equals("background") && !role.equals("surface") && !role.equals("text");
  }

  private static String suffix(boolean mode) { return mode ? "_dark" : "_light"; }

  private static String key(String role, boolean mode) { return role + suffix(mode); }

  String key(String role) { return key(role, dark); }

  String selected(boolean mode) {
    String saved = prefs.getString("preset" + suffix(mode), null);
    if (saved != null) return saved;
    for (String role : ROLES) {
      if (prefs.contains(key(role, mode)) || isSharedLegacyRole(role) && prefs.contains(role)) return "custom";
    }
    return defaultPalette(mode).id;
  }

  Palette[] presets(boolean mode) { return mode ? DARK : LIGHT; }

  String presetLabel(boolean mode) {
    String id = selected(mode);
    return "custom".equals(id) ? "Custom colors" : find(mode, id).label;
  }

  void selectPreset(boolean mode, String name) {
    prefs.edit().putString("preset" + suffix(mode), name).apply();
  }

  SharedPreferences.Editor editCustom(boolean mode) {
    SharedPreferences.Editor editor = prefs.edit();
    String current = selected(mode);
    if (!"custom".equals(current)) {
      for (String role : ROLES) editor.putInt(key(role, mode), color(role, mode));
      editor.putString("custom_base" + suffix(mode), current);
    }
    return editor.putString("preset" + suffix(mode), "custom");
  }

  void resetRole(String role) {
    if (!"custom".equals(selected(dark))) return;
    Palette base = find(dark, prefs.getString("custom_base" + suffix(dark), defaultPalette(dark).id));
    int index = 0;
    while (index < ROLES.length - 1 && !ROLES[index].equals(role)) index++;
    prefs.edit().putInt(key(role), base.colors[index]).apply();
  }

  void reset() {
    SharedPreferences.Editor editor = prefs.edit();
    for (String role : ROLES) editor.remove(role).remove(key(role, true)).remove(key(role, false));
    editor.remove("preset_dark").remove("preset_light")
        .remove("custom_base_dark").remove("custom_base_light")
        .remove("darkGray").remove("customColors").apply();
  }

  private static Palette defaultPalette(boolean mode) { return (mode ? DARK : LIGHT)[0]; }

  private Palette find(boolean mode, String id) {
    for (Palette palette : presets(mode)) if (palette.id.equals(id)) return palette;
    return defaultPalette(mode);
  }

  int muted() { return blend(color("text"), color("surface"), .42f); }

  static int blend(int a, int b, float amount) {
    return Color.rgb(
        (int) (Color.red(a) * (1 - amount) + Color.red(b) * amount),
        (int) (Color.green(a) * (1 - amount) + Color.green(b) * amount),
        (int) (Color.blue(a) * (1 - amount) + Color.blue(b) * amount));
  }

  static final class Palette {
    final String id, label;
    final int[] colors;

    Palette(String id, String label, int... colors) {
      this.id = id;
      this.label = label;
      this.colors = colors;
    }
  }
}

final class ThemeSync {
    static final Uri CURRENT = Uri.parse("content://com.zoeykl.SimpleFiles.theme/current");
    static final String[] ROLES = {
            "background", "surface", "text", "accent", "toolbarColor", "folderColor", "fileColor"
    };

    private ThemeSync() { }

    static Palette local(Appearance appearance) {
        int[] colors = new int[ROLES.length];
        for (int i = 0; i < ROLES.length; i++) colors[i] = appearance.color(ROLES[i]);
        return new Palette(appearance.dark, colors);
    }

    static Palette fromFiles(Context context) {
        try (Cursor cursor = context.getContentResolver().query(CURRENT, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int dark = cursor.getInt(cursor.getColumnIndexOrThrow("dark"));
            int[] colors = new int[ROLES.length];
            for (int i = 0; i < ROLES.length; i++) {
                int column = cursor.getColumnIndexOrThrow(ROLES[i]);
                if (cursor.isNull(column)) return null;
                colors[i] = cursor.getInt(column);
            }
            return new Palette(dark != 0, colors);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static final class Palette {
        final boolean dark;
        final int[] colors;

        Palette(boolean dark, int[] colors) {
            this.dark = dark;
            this.colors = colors;
        }

        int color(String role) {
            for (int i = 0; i < ROLES.length; i++) if (ROLES[i].equals(role)) return colors[i];
            throw new IllegalArgumentException("Unknown theme role");
        }

        boolean sameColors(Palette other) {
            return other != null && dark == other.dark && Arrays.equals(colors, other.colors);
        }
    }
}
