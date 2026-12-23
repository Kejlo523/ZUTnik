package pl.kejlo.zutnik;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class PlanWidgetVariantsIntegrationTest {
    @Test
    public void androidOffersExactlyTheFiveDailyWidgetStyles() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        List<AppWidgetProviderInfo> widgets = AppWidgetManager.getInstance(context)
                .getInstalledProvidersForPackage(context.getPackageName(), Process.myUserHandle());
        PlanDayWidgetProvider[] providers = {
                new PlanDayWidgetProvider(), new PlanBandWidgetProvider(), new PlanGraphiteWidgetProvider(),
                new PlanRailWidgetProvider(), new PlanPastelWidgetProvider()
        };
        int[] labels = {
                R.string.plan_widget_live_label, R.string.plan_widget_band_label,
                R.string.plan_widget_graphite_label, R.string.plan_widget_rail_label,
                R.string.plan_widget_pastel_label
        };
        int[] previews = {
                R.layout.widget_plan_live_preview, R.layout.widget_plan_band_preview,
                R.layout.widget_plan_graphite_preview, R.layout.widget_plan_rail_preview,
                R.layout.widget_plan_pastel_preview
        };
        assertEquals(providers.length, widgets.size());
        for (int i = 0; i < providers.length; i++) {
            PlanDayWidgetProvider provider = providers[i];
            ComponentName name = new ComponentName(context, provider.getClass());
            AppWidgetProviderInfo info = widgets.stream().filter(widget -> name.equals(widget.provider))
                    .findFirst().orElseThrow(() -> new AssertionError("Widget is missing: " + name));
            assertEquals(provider.style().layout, info.initialLayout);
            assertEquals(labels[i], context.getPackageManager().getReceiverInfo(name, 0).labelRes);
            assertEquals(R.mipmap.ic_zut_logo_round, info.previewImage);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                assertEquals(previews[i], info.previewLayout);
            }
        }
    }

    @Test
    public void eachRemoteViewsRowDisplaysTheClassAndTheLiveRowShowsItsProgress() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        PlanRepository.PlanEventUi event = new PlanRepository.PlanEventUi();
        event.title = "Programowanie";
        event.room = "WI2-215";
        event.group = "L3";
        event.startMin = 615;
        event.endMin = 705;
        event.startStr = "10:15";
        event.endStr = "11:45";
        event.typeClass = "week-event-type-lab";
        event.typeLabel = "Laboratorium";
        LocalDate date = LocalDate.of(2026, 12, 15);
        LocalDateTime classTime = date.atTime(11, 0);

        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            FrameLayout parent = new FrameLayout(context);
            for (PlanWidgetStyle style : PlanWidgetStyle.values()) {
                View row = PlanDayWidgetService.buildRow(context, style, event, date, classTime, true, true)
                        .apply(context, parent);
                assertEquals(style.name(), event.title, ((TextView) row.findViewById(R.id.itemTitle)).getText());
                assertTrue(style.name(), ((TextView) row.findViewById(R.id.itemRoom))
                        .getText().toString().contains(event.room));
                TextView end = row.findViewById(R.id.itemTimeEnd);
                TextView time = row.findViewById(R.id.itemTime);
                assertTrue(style.name(), time.getText().toString().contains(event.startStr));
                assertTrue(style.name(), (end != null ? end : time).getText().toString().contains(event.endStr));
                if (style == PlanWidgetStyle.LIVE) {
                    ProgressBar progress = row.findViewById(R.id.itemProgress);
                    assertEquals(View.VISIBLE, progress.getVisibility());
                    assertEquals(90, progress.getMax());
                    assertEquals(45, progress.getProgress());
                }
            }
        });
    }
}
