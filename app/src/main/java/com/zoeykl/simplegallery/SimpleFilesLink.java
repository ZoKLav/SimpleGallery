package com.zoeykl.simplegallery;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

final class SimpleFilesLink {
    static final String ORIGINAL_PACKAGE = "com.zoeykl.SimpleFiles";
    static final String PICKER_CLASS = ORIGINAL_PACKAGE + ".PickerActivity";

    private SimpleFilesLink() { }

    static boolean isPackage(String name) { return ORIGINAL_PACKAGE.equalsIgnoreCase(name); }

    static Intent pickerIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        return intent;
    }

    static ComponentName findPicker(Context context) {
        for (ResolveInfo match : context.getPackageManager().queryIntentActivities(
                pickerIntent(), PackageManager.MATCH_DEFAULT_ONLY)) {
            if (match.activityInfo != null && isPackage(match.activityInfo.packageName)
                    && (PICKER_CLASS.equals(match.activityInfo.name)
                        || (match.activityInfo.packageName + ".PickerActivity").equals(match.activityInfo.name))) {
                return new ComponentName(match.activityInfo.packageName, match.activityInfo.name);
            }
        }
        return null;
    }
}
