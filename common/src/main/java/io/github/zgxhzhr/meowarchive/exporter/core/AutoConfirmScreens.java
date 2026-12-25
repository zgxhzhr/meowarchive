package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;

import java.util.Locale;

/**
 * 无人值守时自动确认「可以安全继续」的模态框（实验性设置、数据包不匹配等）。
 * <p>
 * 仅在配置了 world 时生效；进了世界之后的界面一律不管。
 * 黑名单优先于白名单，同一个屏幕实例只处理一次，单次运行最多点击 {@link #MAX_CLICKS} 次。
 */
public final class AutoConfirmScreens {
    /** 单次无人值守运行的点击上限，防止在循环框里无限点。 */
    private static final int MAX_CLICKS = 5;
    /** 白名单：命中即点，数组顺序即优先级。 */
    private static final String[] WHITELIST = {
            "i know what i'm doing", "我知道我在做什么",
            "load anyway", "proceed anyway", "仍然载入", "仍然继续",
            "proceed", "continue", "继续", "继续游戏",
            "yes", "ok", "是", "确定", "好",
            "allow", "enable", "允许", "启用"
    };
    /** 黑名单：会终止流程或产生副作用，永远不点。 */
    private static final String[] BLACKLIST = {
            "cancel", "back", "quit", "exit", "disconnect", "delete", "backup",
            "without saving",
            "取消", "返回", "退出", "删除", "备份", "以后再说", "不保存"
    };
    /** 过渡界面：类名包含这些片段时跳过。 */
    private static final String[] TRANSIENT = {
            "progress", "loading", "receiving", "downloadterrain", "connecting", "genericdirtmessage"
    };

    /** 1.21.11+ 的 onPress 需要输入事件，用空输入模拟一次点击。 */
    private static final InputWithModifiers CLICK = new InputWithModifiers() {
        @Override
        public int input() {
            return 0;
        }

        @Override
        public int modifiers() {
            return 0;
        }
    };
    private static Screen lastHandled;
    private static int clicks;

    private AutoConfirmScreens() {
    }

    /** 新一轮无人值守开始时清空计数与「已处理屏幕」。 */
    public static void reset() {
        lastHandled = null;
        clicks = 0;
    }

    /** 每个客户端 tick 调用一次，内部自行判断是否该动手。 */
    public static void onClientTick(Minecraft mc) {
        if (!AutoExport.isAutoConfirmEnabled() || !AutoExport.isUnattended()) {
            return;
        }
        if (mc.level != null) {
            return;
        }
        Screen screen = mc.gui.screen();
        if (screen == null || screen == lastHandled) {
            return;
        }
        String screenName = screen.getClass().getSimpleName();
        if (screenName.equals("TitleScreen") || isTransient(screenName)) {
            return;
        }
        if (clicks >= MAX_CLICKS) {
            lastHandled = screen;
            ExporterLog.LOG.warn("[meowarchive] 自动确认已达上限（{}），停止", MAX_CLICKS);
            return;
        }
        StringBuilder reason = new StringBuilder();
        AbstractButton button = pick(screen, reason);
        lastHandled = screen;
        if (button == null) {
            ExporterLog.LOG.warn("[meowarchive] 自动确认跳过：screen={} 原因={}", screenName, reason);
            return;
        }
        String label = button.getMessage().getString();
        int index = ++clicks;
        ExporterLog.LOG.info("[meowarchive] 自动确认：screen={} button=\"{}\" (#{}){}",
                screenName, label, index, reason.length() == 0 ? "" : "，" + reason);
        button.onPress(CLICK);
    }

    /** 按白名单优先级挑按钮：先整串相等，再包含；ConfirmScreen 允许第一位兜底。 */
    private static AbstractButton pick(Screen screen, StringBuilder reason) {
        AbstractButton exact = null;
        AbstractButton contains = null;
        int exactRank = Integer.MAX_VALUE;
        int containsRank = Integer.MAX_VALUE;
        boolean sawButton = false;
        boolean sawBlacklisted = false;
        for (Object child : screen.children()) {
            if (!(child instanceof AbstractButton)) {
                continue;
            }
            AbstractButton button = (AbstractButton) child;
            if (!button.isVisible() || !button.active) {
                continue;
            }
            sawButton = true;
            String text = normalize(button.getMessage().getString());
            if (text.isEmpty()) {
                continue;
            }
            if (isBlacklisted(text)) {
                sawBlacklisted = true;
                continue;
            }
            for (int i = 0; i < WHITELIST.length; i++) {
                if (i >= exactRank && i >= containsRank) {
                    break;
                }
                if (i < exactRank && text.equals(WHITELIST[i])) {
                    exact = button;
                    exactRank = i;
                }
                if (i < containsRank && text.contains(WHITELIST[i])) {
                    contains = button;
                    containsRank = i;
                }
            }
        }
        if (exact != null) {
            return exact;
        }
        if (contains != null) {
            return contains;
        }
        if (isConfirmScreen(screen)) {
            for (Object child : screen.children()) {
                if (!(child instanceof AbstractButton)) {
                    continue;
                }
                AbstractButton button = (AbstractButton) child;
                if (!button.isVisible() || !button.active) {
                    continue;
                }
                if (isBlacklisted(normalize(button.getMessage().getString()))) {
                    continue;
                }
                reason.append("按 ConfirmScreen 第一位兜底");
                return button;
            }
        }
        if (sawBlacklisted) {
            reason.append("黑名单");
        } else if (!sawButton) {
            reason.append("无按钮");
        } else if (isConfirmScreen(screen)) {
            reason.append("无匹配按钮");
        } else {
            reason.append("非 ConfirmScreen");
        }
        return null;
    }

    private static boolean isConfirmScreen(Screen screen) {
        String name = screen.getClass().getSimpleName();
        return name.equals("ConfirmScreen") || name.equals("GuiYesNo") || name.equals("GuiConfirmOpenLink");
    }

    private static boolean isTransient(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String part : TRANSIENT) {
            if (lower.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlacklisted(String text) {
        for (String word : BLACKLIST) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** 去首尾空白、去掉尾部标点后转小写；中英混排都能比较。 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        while (!value.isEmpty()) {
            char last = value.charAt(value.length() - 1);
            if (last == '!' || last == '.' || last == '。' || last == '！' || last == '?' || last == '？') {
                value = value.substring(0, value.length() - 1).trim();
            } else {
                break;
            }
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
