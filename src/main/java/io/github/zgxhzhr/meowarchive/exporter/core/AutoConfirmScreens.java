package io.github.zgxhzhr.meowarchive.exporter.core;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 无人值守时自动确认「可以安全继续」的模态框（实验性设置、数据包不匹配等）。
 * <p>
 * 旧版 GUI 没有 Screen#children()，按钮列表通过反射读取；规则与新版本一致：
 * 黑名单优先、同一屏幕只处理一次、单次运行最多点击 {@link #MAX_CLICKS} 次。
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

    private static GuiScreen lastHandled;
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
        if (mc.theWorld != null) {
            return;
        }
        GuiScreen screen = mc.currentScreen;
        if (screen == null || screen == lastHandled) {
            return;
        }
        String screenName = screen.getClass().getSimpleName();
        if (screenName.equals("GuiMainMenu") || screenName.equals("TitleScreen") || isTransient(screenName)) {
            return;
        }
        if (clicks >= MAX_CLICKS) {
            lastHandled = screen;
            ExporterLog.LOG.warn("[meowarchive] 自动确认已达上限（{}），停止", MAX_CLICKS);
            return;
        }
        StringBuilder reason = new StringBuilder();
        GuiButton button = pick(buttons(screen), screen, reason);
        lastHandled = screen;
        if (button == null) {
            ExporterLog.LOG.warn("[meowarchive] 自动确认跳过：screen={} 原因={}", screenName, reason);
            return;
        }
        String label = button.displayString == null ? "" : button.displayString;
        int index = ++clicks;
        ExporterLog.LOG.info("[meowarchive] 自动确认：screen={} button=\"{}\" (#{}){}",
                screenName, label, index, reason.length() == 0 ? "" : "，" + reason);
        button.mousePressed(mc, button.xPosition + button.width / 2, button.yPosition + button.height / 2);
    }

    /** 按白名单优先级挑按钮：先整串相等，再包含；确认框允许第一位兜底。 */
    private static GuiButton pick(List<GuiButton> buttons, GuiScreen screen, StringBuilder reason) {
        GuiButton exact = null;
        GuiButton contains = null;
        int exactRank = Integer.MAX_VALUE;
        int containsRank = Integer.MAX_VALUE;
        boolean sawButton = false;
        boolean sawBlacklisted = false;
        for (GuiButton button : buttons) {
            if (button == null || !button.visible || !button.enabled) {
                continue;
            }
            sawButton = true;
            String text = normalize(button.displayString);
            if (text.length() == 0) {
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
            for (GuiButton button : buttons) {
                if (button == null || !button.visible || !button.enabled) {
                    continue;
                }
                if (isBlacklisted(normalize(button.displayString))) {
                    continue;
                }
                reason.append("按确认框第一位兜底");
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
            reason.append("非确认框");
        }
        return null;
    }

    private static boolean isConfirmScreen(GuiScreen screen) {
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

    @SuppressWarnings("unchecked")
    private static List<GuiButton> buttons(GuiScreen screen) {
        try {
            Field field = GuiScreen.class.getDeclaredField("buttonList");
            field.setAccessible(true);
            Object value = field.get(screen);
            if (value instanceof List) {
                return (List<GuiButton>) value;
            }
        } catch (Throwable ignored) {
        }
        return Collections.emptyList();
    }

    /** 去首尾空白、去掉尾部标点后转小写；中英混排都能比较。 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        while (value.length() > 0) {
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
