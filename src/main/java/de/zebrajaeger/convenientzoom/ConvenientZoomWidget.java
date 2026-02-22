package de.zebrajaeger.convenientzoom;

import com.intellij.ide.ui.UISettings;
import com.intellij.ide.ui.UISettingsListener;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.PopupStep;
import com.intellij.openapi.ui.popup.util.BaseListPopupStep;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.openapi.wm.StatusBarWidget;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.util.Consumer;
import com.intellij.util.messages.MessageBusConnection;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.event.MouseEvent;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

public class ConvenientZoomWidget implements StatusBarWidget, StatusBarWidget.TextPresentation, Disposable {

    private final Project project;
    private volatile StatusBar statusBar;
    private volatile MessageBusConnection connection;

    public ConvenientZoomWidget(Project project) {
        this.project = project;
    }

    @Override
    public @NotNull String ID() {
        return "ConvenientZoomWidget";
    }

    @Override
    public void install(@NotNull StatusBar statusBar) {
        this.statusBar = statusBar;

        // “Zoom” triggert je nach IDE-Version nicht immer ein dediziertes Event.
        // UISettingsListener ist der pragmatische Weg: bei UI/Scaling-Änderungen neu zeichnen.
        this.connection = project.getMessageBus().connect(this);

        UISettingsListener uiSettingsListener = uiSettings -> {
            StatusBar sb = this.statusBar;
            if (sb != null) {
                sb.updateWidget(ID());
            }
        };
        this.connection.subscribe(UISettingsListener.TOPIC, uiSettingsListener);
    }

    @Override
    public @NotNull WidgetPresentation getPresentation() {
        return this;
    }

    @Override
    public @NotNull String getText() {
        return readIdeZoomPercent()
                .map(integer -> "Zoom: " + integer + "%")
                .orElse("Zoom: ? %");
    }

    @Override
    public float getAlignment() {
        return JComponent.CENTER_ALIGNMENT;
    }

    @Override
    public @Nullable String getTooltipText() {
        return "IDE UI Zoom/Scaling (Accessibility Zoom)";
    }

    @Override
    public Consumer<MouseEvent> getClickConsumer() {
        return this::showZoomPopup;
    }

    private void showZoomPopup(MouseEvent e) {
        StatusBar sb = this.statusBar;
        if (sb == null) return;

        List<Integer> values = List.of(50, 60, 70, 80, 90, 100, 110, 120, 150, 200);

        BaseListPopupStep<Integer> step = new BaseListPopupStep<>("IDE Zoom", values) {
            @Override
            public @NotNull String getTextFor(Integer value) {
                return value + "%";
            }

            @Override
            public PopupStep<?> onChosen(Integer selectedValue, boolean finalChoice) {
                if (selectedValue != null) {
                    setIdeZoomPercent(selectedValue);
                    // Anzeige refreshen
                    StatusBar bar = ConvenientZoomWidget.this.statusBar;
                    if (bar != null) bar.updateWidget(ID());
                }
                return FINAL_CHOICE;
            }
        };

        JBPopup popup = JBPopupFactory.getInstance().createListPopup(step);
        // Popup an Mausposition zeigen (Statusbar-sicher)
        popup.show(new RelativePoint(e));
    }

    private void resetIdeScaleToDefault(MouseEvent e) {
        StatusBar sb = this.statusBar;
        if (sb == null) return;

        ActionManager am = ActionManager.getInstance();
        AnAction action = am.getAction("ResetIdeScaleAction");
        if (action == null) return;

        am.tryToExecute(
                action,
                e,
                sb.getComponent(),
                ActionPlaces.STATUS_BAR_PLACE,
                true
        );

        // Optional: Widget refresh (oft nicht nötig, aber ok)
        sb.updateWidget(ID());
    }

    @Override
    public void dispose() {
        // MessageBusConnection wird automatisch via connect(this) disposed,
        // aber wir nullen trotzdem sauber:
        this.connection = null;
        this.statusBar = null;
    }

    public static Optional<Integer> readIdeZoomPercent() {
        UISettings s = UISettings.getInstance();

        Integer result;
        // Variante A: getIdeScale() -> float (z.B. 0.9f)
        result = tryInvokeScaleFloat(s, "getIdeScale");
        if (result != null) {
            return Optional.of(result);
        }

        // Variante B: getIdeScalePercent() -> int (z.B. 90)
        return Optional.ofNullable(tryInvokeInt(s, "getIdeScalePercent"));
    }

    private static Integer tryInvokeScaleFloat(Object target, @SuppressWarnings("SameParameterValue") String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object v = m.invoke(target);
            if (!(v instanceof Number)) return null;
            float scale = ((Number) v).floatValue();
            // sauber runden: 0.9 -> 90
            return Math.round(scale * 100f);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer tryInvokeInt(Object target, @SuppressWarnings("SameParameterValue") String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            Object v = m.invoke(target);
            if (!(v instanceof Number)) return null;
            return ((Number) v).intValue();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setIdeZoomPercent(int percent) {
        UISettings s = UISettings.getInstance();

        // bevorzugt: float scale (0.7, 0.9, 1.0, 1.2, 2.0)
        float scale = percent / 100.0f;

        boolean ok = false;

        // Variante A: setIdeScale(float)
        ok = tryInvokeVoid1(s, "setIdeScale", float.class, scale);

        // Variante B: setIdeScalePercent(int)
        if (!ok) {
            ok = tryInvokeVoid1(s, "setIdeScalePercent", int.class, percent);
        }

        // Änderungen broadcasten (UI aktualisiert sich dann sofort)
        // In vielen Versionen ist das öffentlich, ansonsten per Reflection.

        //noinspection StatementWithEmptyBody
        if (!tryInvokeVoid0(s, "fireUISettingsChanged")) {
            // Wenn es keine fireUISettingsChanged() gibt: keine Panik.
            // UISettingsListener wird i.d.R. trotzdem feuern, aber das hier ist das "sichere" Signal.
        }
    }

    private static boolean tryInvokeVoid1(Object target, @SuppressWarnings("SameParameterValue") String methodName,
                                          Class<?> argType,
                                          Object argVal) {
        try {
            Method m = target.getClass().getMethod(methodName, argType);
            m.invoke(target, argVal);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean tryInvokeVoid0(Object target,
                                          @SuppressWarnings("SameParameterValue") String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            m.invoke(target);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
