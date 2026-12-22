package top.niunaijun.blackbox.utils.compat;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.CloneLabels;
import top.niunaijun.blackbox.core.CloneStyles;
import top.niunaijun.blackbox.utils.CloneBadge;

/**
 * The copy's task in Android's Recents screen (clone switching, phase 1).
 *
 * Where the task comes from: every copy activity runs in a stub (ProxyActivity$Pn); a new task
 * is created by ActivityStack.startActivityInNewTaskLocked (server process), which starts the
 * stub with FLAG_ACTIVITY_NEW_TASK | NEW_DOCUMENT | MULTIPLE_TASK. Recents shows that task with
 * the TaskDescription of its activities, which only the copy's own process sets: at every
 * activity's onCreate (AppInstrumentation.checkActivity -> ActivityCompat.fix for the task root,
 * then applyCloneLabel) and whenever the app itself calls setTaskDescription (IActivityClient /
 * IActivityTaskManager / IActivityManager proxies -> {@link #fix}). All of them now give the copy's
 * display name (the name the user gave it, else «&lt;app&gt; &lt;n&gt;») and its icon with the number
 * badge in its accent color; the app's own colors are kept.
 */
public class TaskDescriptionCompat {
    private static final String TAG = "TaskDescriptionCompat";

    private static String sIconKey;
    private static Bitmap sIcon;

    public static ActivityManager.TaskDescription fix(ActivityManager.TaskDescription td) {
        try {
            String label = getTaskDescriptionLabel(BlackBoxCore.getUserId(), getApplicationLabel());
            Bitmap icon = td.getIcon();
            // Ours already (applyCloneLabel, or Activity.setTaskDescription's scaled copy of it).
            if (label.equals(td.getLabel()) && icon != null) return td;
            Bitmap badged = cloneIcon(null);
            return withLabelAndIcon(td, label, badged != null ? badged : icon);
        } catch (Throwable t) {
            Log.w(TAG, "fix: " + t);
            String label = td.getLabel();
            if (label != null && td.getIcon() != null) return td;
            label = String.format(Locale.CHINA, "[B%d]%s", BlackBoxCore.getUserId(), getApplicationLabel());
            return new ActivityManager.TaskDescription(label, null, td.getPrimaryColor());
        }
    }

    /**
     * The copy's name in recents: the name the user gave it («تغییر نام»), else the app's label
     * and the copy's number («واتساپ ۲»; userId 0 is copy ۱), as Hamzad's own list shows it.
     */
    public static String getTaskDescriptionLabel(int userId, CharSequence label) {
        String custom = CloneLabels.get(BlackBoxCore.getAppPackageName(), userId);
        if (custom != null) return custom;
        String base = label == null ? "" : label.toString().trim();
        if (base.isEmpty()) base = "برنامه";
        return base + " " + CloneBadge.persian(userId + 1);
    }

    /** The TaskDescription every activity of the copy sets at onCreate (name + badged icon). */
    public static ActivityManager.TaskDescription cloneDescription(Activity activity) {
        int userId = BlackBoxCore.getUserId();
        CharSequence appLabel = null;
        try {
            appLabel = activity.getApplicationInfo().loadLabel(activity.getPackageManager());
        } catch (Throwable t) {
            Log.w(TAG, "app label: " + t);
        }
        return new ActivityManager.TaskDescription(getTaskDescriptionLabel(userId, appLabel), cloneIcon(activity));
    }

    /**
     * The copy's app icon with its number in its accent color, at the launcher's large icon size.
     * Drawn once per color (cached); the icon comes from [activity] when given.
     */
    public static synchronized Bitmap cloneIcon(Activity activity) {
        String pkg = BlackBoxCore.getAppPackageName();
        int userId = BlackBoxCore.getUserId();
        Integer stored = CloneStyles.color(pkg, userId);
        int color = stored != null ? stored : CloneBadge.DEFAULT_COLOR;
        int size = 192;
        try {
            ActivityManager am = (ActivityManager) BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null && am.getLauncherLargeIconSize() > 0) size = am.getLauncherLargeIconSize();
        } catch (Throwable ignored) {
        }
        String key = pkg + "@" + userId + "#" + color + "#" + size;
        if (key.equals(sIconKey) && sIcon != null) return sIcon;
        Drawable appIcon = null;
        if (activity != null) {
            try {
                appIcon = activity.getApplicationInfo().loadIcon(activity.getPackageManager());
            } catch (Throwable ignored) {
            }
        }
        if (appIcon == null) appIcon = getApplicationIcon();
        Bitmap b = CloneBadge.draw(appIcon, userId + 1, color, size);
        if (b != null) {
            sIconKey = key;
            sIcon = b;
        }
        return b;
    }

    /**
     * A copy of [td] (its colors kept) with [label] and [icon]. Uses the hidden setters when they
     * can be reached, else the public constructor (label, icon, primary color).
     */
    private static ActivityManager.TaskDescription withLabelAndIcon(ActivityManager.TaskDescription td, String label, Bitmap icon) {
        try {
            ActivityManager.TaskDescription copy = new ActivityManager.TaskDescription(td);
            Method setLabel = ActivityManager.TaskDescription.class.getDeclaredMethod("setLabel", String.class);
            setLabel.setAccessible(true);
            setLabel.invoke(copy, label);
            if (icon != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Method setIcon = ActivityManager.TaskDescription.class.getDeclaredMethod("setIcon", Icon.class);
                    setIcon.setAccessible(true);
                    setIcon.invoke(copy, Icon.createWithBitmap(icon));
                } else {
                    Method setIcon = ActivityManager.TaskDescription.class.getDeclaredMethod("setIcon", Bitmap.class);
                    setIcon.setAccessible(true);
                    setIcon.invoke(copy, icon);
                }
            }
            return copy;
        } catch (Throwable t) {
            return new ActivityManager.TaskDescription(label, icon, td.getPrimaryColor());
        }
    }

    private static CharSequence getApplicationLabel() {
        try {
            PackageManager pm = BlackBoxCore.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(BlackBoxCore.getAppPackageName(), 0));
        } catch (Throwable e) {
            return null;
        }
    }

    private static Drawable getApplicationIcon() {
        try {
            return BlackBoxCore.getPackageManager().getApplicationIcon(BlackBoxCore.getAppPackageName());
        } catch (Throwable e) {
            return null;
        }
    }
}
