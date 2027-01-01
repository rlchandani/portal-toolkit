/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * For the emulator only, started with app_process as "uiautomator" is. "dump" writes what is on the screen like
 * "uiautomator dump", without waiting for a still screen (a clock on Home never lets it be still). "type BASE64" puts a
 * text into the field that has the focus: "input text" cannot type an emoji. "dump all" writes every window, the one on top first:
 * Android does not count the open notices as the active window when they lie over a call page. "watch BASE64 MS" looks again and again for some
 * words (one per line) and tells for every look when it began, when it ended, whose window it was and which words were there.
 * "beside" is "dump all" that leaves the accessibility services at work; otherwise Android ends them while this looks, and with them
 * every window that they show.
 */
public final class Eyes {
    public static void main(String[] words) throws Exception {
        int code = 1;
        if (words[0].equals("beside")) System.exit(beside());
        Class<?> type = Class.forName("com.android.uiautomator.core.UiAutomationShellWrapper");
        Object shell = type.getDeclaredConstructor().newInstance();
        type.getMethod("connect").invoke(shell);
        try {
            UiAutomation automation = (UiAutomation) type.getMethod("getUiAutomation").invoke(shell);
            AccessibilityServiceInfo info = automation.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            automation.setServiceInfo(info);
            if (words[0].equals("watch")) {
                String list = new String(Base64.decode(words[1], Base64.DEFAULT), "UTF-8");
                watch(automation, info, list.toLowerCase(Locale.ROOT).split("\n"), Long.parseLong(words[2]));
                code = 0;
            } else if (words[0].equals("dump") && words.length > 1) {
                code = dumpAll(automation, info);
            } else {
                AccessibilityNodeInfo root = null;
                for (int i = 0; i < 30 && root == null; i++) {
                    root = automation.getRootInActiveWindow();
                    if (root == null) Thread.sleep(100);
                }
                if (root == null) System.out.println("NO WINDOW");
                else if (words[0].equals("dump")) code = dump(root);
                else code = type(root, new String(Base64.decode(words[1], Base64.DEFAULT), "UTF-8"));
            }
        } finally {
            type.getMethod("disconnect").invoke(shell);
        }
        System.exit(code);
    }

    private static void watch(UiAutomation automation, AccessibilityServiceInfo info, String[] words, long lasts) throws Exception {
        long until = System.currentTimeMillis() + lasts;
        while (System.currentTimeMillis() < until) {
            long begin = System.currentTimeMillis();
            automation.setServiceInfo(info);            // forgets what was read before: every look is a new one
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            StringBuilder seen = new StringBuilder();
            if (root != null) {
                StringBuilder all = new StringBuilder();
                Rect outer = new Rect();
                root.getBoundsInScreen(outer);
                words(root, outer, all);
                String text = all.toString().toLowerCase(Locale.ROOT);
                for (int i = 0; i < words.length; i++) if (text.contains(words[i])) seen.append(seen.length() > 0 ? "," : "").append(i);
            }
            System.out.println("LOOK " + begin + " " + System.currentTimeMillis() + " " + (root == null ? "none" : root.getPackageName())
                    + " " + (seen.length() > 0 ? seen : "-"));
            System.out.flush();
            Thread.sleep(60);
        }
        System.out.println("WATCHED");
        System.out.flush();
    }

    private static void words(AccessibilityNodeInfo node, Rect outer, StringBuilder out) {
        Rect box = new Rect();
        node.getBoundsInScreen(box);
        if (box.intersect(outer)) out.append(node.getText()).append('\n').append(node.getContentDescription()).append('\n');
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser()) words(child, outer, out);
        }
    }

    private static int beside() throws Exception {
        HandlerThread thread = new HandlerThread("eyes");
        thread.start();
        Object connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
        Constructor<UiAutomation> made = UiAutomation.class.getDeclaredConstructor(Looper.class, Class.forName("android.app.IUiAutomationConnection"));
        made.setAccessible(true);
        UiAutomation automation = made.newInstance(thread.getLooper(), connection);
        Method connect = UiAutomation.class.getDeclaredMethod("connect", int.class);
        connect.setAccessible(true);
        connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        try {
            AccessibilityServiceInfo info = automation.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            return dumpAll(automation, info);
        } finally {
            Method disconnect = UiAutomation.class.getDeclaredMethod("disconnect");
            disconnect.setAccessible(true);
            disconnect.invoke(automation);
        }
    }

    private static int dumpAll(UiAutomation automation, AccessibilityServiceInfo info) throws Exception {
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
        StringBuilder out = new StringBuilder("<?xml version='1.0' encoding='UTF-8'?><hierarchy>");
        for (int i = 0; i < 20 && automation.getWindows().isEmpty(); i++) Thread.sleep(100);
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            Rect all = new Rect();
            root.getBoundsInScreen(all);
            node(root, all, out);
        }
        System.out.println(out.append("</hierarchy>"));
        System.out.flush();
        return 0;
    }

    private static int dump(AccessibilityNodeInfo root) {
        StringBuilder out = new StringBuilder("<?xml version='1.0' encoding='UTF-8'?><hierarchy>");
        Rect all = new Rect();
        root.getBoundsInScreen(all);
        node(root, all, out);
        System.out.println(out.append("</hierarchy>"));
        System.out.flush();
        return 0;
    }

    private static void node(AccessibilityNodeInfo node, Rect outer, StringBuilder out) {
        Rect box = new Rect();
        node.getBoundsInScreen(box);
        if (!box.intersect(outer)) box.setEmpty();
        out.append("<node");
        put(out, "text", node.getText());
        put(out, "content-desc", node.getContentDescription());
        put(out, "class", node.getClassName());
        put(out, "package", node.getPackageName());
        put(out, "clickable", String.valueOf(node.isClickable()));
        put(out, "enabled", String.valueOf(node.isEnabled()));
        put(out, "checked", String.valueOf(node.isChecked()));
        put(out, "focused", String.valueOf(node.isFocused()));
        put(out, "scrollable", String.valueOf(node.isScrollable()));
        put(out, "bounds", "[" + box.left + "," + box.top + "][" + box.right + "," + box.bottom + "]");
        out.append(">");
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser()) node(child, outer, out);
        }
        out.append("</node>");
    }

    /** Half an emoji becomes U+FFFD, which no text of ours has. */
    private static void put(StringBuilder out, String name, CharSequence value) {
        out.append(' ').append(name).append("=\"");
        String text = value == null ? "" : value.toString();
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (c >= 0xD800 && c <= 0xDFFF) c = 0xFFFD;
            if (c < 32) c = 32;
            if (c > 126 || c == '<' || c == '>' || c == '&' || c == '"') out.append("&#").append(c).append(';');
            else out.append((char) c);
        }
        out.append('"');
    }

    private static int type(AccessibilityNodeInfo root, String text) {
        AccessibilityNodeInfo field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (field == null) {
            System.out.println("NO FIELD HAS THE FOCUS");
            return 1;
        }
        Bundle words = new Bundle();
        words.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean done = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, words);
        System.out.println(done ? "TYPED" : "REFUSED");
        return done ? 0 : 1;
    }
}
