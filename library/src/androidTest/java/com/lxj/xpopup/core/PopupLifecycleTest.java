package com.lxj.xpopup.core;

import android.app.Instrumentation;
import android.content.Intent;
import android.test.InstrumentationTestCase;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;

import com.lxj.xpopup.R;
import com.lxj.xpopup.enums.PopupStatus;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Run with :library:connectedDebugAndroidTest. No sleeps or network dependencies. */
@SuppressWarnings("deprecation")
public class PopupLifecycleTest extends InstrumentationTestCase {
    private PopupHostActivity activity;

    @Override protected void setUp() throws Exception {
        super.setUp();
        Intent intent = new Intent(getInstrumentation().getTargetContext(), PopupHostActivity.class);
        activity = (PopupHostActivity) getInstrumentation().startActivitySync(
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        getInstrumentation().waitForIdleSync();
    }

    @Override protected void tearDown() throws Exception {
        if (!activity.isDestroyed()) getInstrumentation().runOnMainSync(activity::finish);
        super.tearDown();
    }

    private static final class Probe extends BasePopupView {
        final StringBuilder events = new StringBuilder();
        CountDownLatch shown = new CountDownLatch(1);
        CountDownLatch dismissed = new CountDownLatch(1);

        Probe(PopupHostActivity activity, boolean viewMode) {
            super(activity);
            popupInfo = new PopupInfo();
            popupInfo.isViewMode = viewMode;
            popupInfo.animationDuration = 0;
            popupInfo.hasShadowBg = false;
            popupInfo.isRequestFocus = false;
        }

        @Override protected int getInnerLayoutId() { return R.layout._xpopup_center_popup_view; }
        @Override protected void onCreate() { events.append("create "); }
        @Override protected void beforeShow() { events.append("beforeShow "); }
        @Override protected void onShow() { events.append("show "); shown.countDown(); }
        @Override protected void beforeDismiss() { events.append("beforeDismiss "); }
        @Override protected void onDismiss() { events.append("dismiss "); dismissed.countDown(); }
    }

    // Capture a copy to simulate a message that removeCallbacks can no longer reach.
    private static Runnable pending(BasePopupView popup) {
        try {
            Field field = BasePopupView.class.getDeclaredField("pendingAttachTask");
            field.setAccessible(true);
            return (Runnable) field.get(popup);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public void testDestroyBeforeAttach() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean mode : new boolean[]{false, true}) {
                Probe p = new Probe(activity, mode);
                p.show();
                Runnable old = pending(p);
                p.destroy();
                p.destroy();
                p.onDestroy();
                old.run();
                assertNull(pending(p));
                assertNull(p.popupInfo);
                assertNull(p.dialog);
                assertTrue(p.isDismiss());
                assertNull(p.getParent());
                try {
                    p.show();
                    fail("Explicit reuse of a destroyed popup must still fail");
                } catch (IllegalArgumentException expected) {
                    assertTrue(expected.getMessage().contains("popupInfo"));
                }
            }
        });
    }

    public void testPendingDismissOverrides() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean mode : new boolean[]{false, true}) {
                for (BasePopupView p : new BasePopupView[]{new Probe(activity, mode),
                        new BottomPopupView(activity), new DrawerPopupView(activity) {},
                        new ImageViewerPopupView(activity)}) {
                    p.popupInfo = new PopupInfo();
                    p.popupInfo.isViewMode = mode;
                    p.popupInfo.isDestroyOnDismiss = true;
                    p.show();
                    Runnable old = pending(p);
                    p.dismiss();
                    old.run();
                    assertTrue(p.isDismiss());
                    assertNull(p.popupInfo);
                    assertNull(p.dialog);
                    assertNull(p.getParent());
                }
            }
        });
    }

    public void testReuseAndCallbackOrder() throws Throwable {
        for (boolean mode : new boolean[]{false, true}) {
            Probe[] ref = new Probe[1];
            runTestOnUiThread(() -> {
                Probe p = ref[0] = new Probe(activity, mode);
                p.show();
                Runnable old = pending(p);
                p.delayDismiss(0);
                p.dismiss();
                assertTrue(p.isDismiss());
                assertNull(pending(p));
                p.show();
                Runnable current = pending(p);
                assertNotSame(old, current);
                p.show();
                old.run();
                assertSame(current, pending(p));
                assertEquals(PopupStatus.Showing, p.popupStatus);
                assertNull(p.dialog);
                assertNull(p.getParent());
            });
            Probe p = ref[0];
            for (int i = 0; i < 2; i++) {
                assertTrue(p.shown.await(5, TimeUnit.SECONDS));
                runTestOnUiThread(() -> {
                    p.show();
                    assertEquals(PopupStatus.Show, p.popupStatus);
                    assertTrue(p.isAttachedToWindow());
                    p.dismiss();
                });
                assertTrue(p.dismissed.await(5, TimeUnit.SECONDS));
                getInstrumentation().waitForIdleSync();
                boolean last = i == 1;
                runTestOnUiThread(() -> {
                    assertTrue(p.isDismiss());
                    assertFalse(p.isAttachedToWindow());
                    if (last) {
                        assertNull(p.popupInfo);
                        assertNull(p.dialog);
                    } else {
                        assertNotNull(p.popupInfo);
                        p.popupInfo.isDestroyOnDismiss = true;
                        p.shown = new CountDownLatch(1);
                        p.dismissed = new CountDownLatch(1);
                        p.show();
                    }
                });
            }
            String cycle = "beforeShow show beforeDismiss dismiss ";
            assertEquals("create " + cycle + cycle, p.events.toString());
        }
    }

    public void testShowDuringDismissAnimation() throws Throwable {
        for (boolean mode : new boolean[]{false, true}) {
            Probe[] ref = new Probe[1];
            runTestOnUiThread(() -> {
                ref[0] = new Probe(activity, mode);
                ref[0].show();
            });
            Probe p = ref[0];
            assertTrue(p.shown.await(5, TimeUnit.SECONDS));
            runTestOnUiThread(() -> {
                p.shown = new CountDownLatch(1);
                p.dismiss();
                p.show();
                p.show();
                assertEquals(PopupStatus.Dismissing, p.popupStatus);
                assertNull(pending(p));
            });
            assertTrue(p.shown.await(5, TimeUnit.SECONDS));
            runTestOnUiThread(() -> {
                assertEquals("create beforeShow show beforeDismiss dismiss beforeShow show ",
                        p.events.toString());
                p.destroy();
            });
        }
    }

    public void testHostDestroyed() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean mode : new boolean[]{false, true}) {
                Probe p = new Probe(activity, mode);
                LifecycleRegistry host = new LifecycleRegistry(activity);
                host.handleLifecycleEvent(Lifecycle.Event.ON_CREATE);
                p.popupInfo.hostLifecycle = host;
                p.show();
                Runnable old = pending(p);
                host.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY);
                old.run();
                assertTrue(p.isDismiss());
                assertNull(p.dialog);
                assertNull(p.popupInfo);
                Probe next = new Probe(activity, mode);
                next.popupInfo.hostLifecycle = host;
                next.show();
                assertTrue(next.isDismiss());
            }
        });
    }

    public void testRecreateWithDelayedDismiss() throws Throwable {
        Probe[] popups = new Probe[2];
        runTestOnUiThread(() -> {
            popups[0] = new Probe(activity, false);
            popups[1] = new Probe(activity, true);
            for (Probe popup : popups) popup.show();
        });
        for (Probe popup : popups) assertTrue(popup.shown.await(5, TimeUnit.SECONDS));
        Instrumentation instrumentation = getInstrumentation();
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                PopupHostActivity.class.getName(), null, false);
        runTestOnUiThread(() -> {
            for (Probe popup : popups) popup.delayDismiss(60000);
            activity.recreate();
        });
        PopupHostActivity replacement = (PopupHostActivity)
                instrumentation.waitForMonitorWithTimeout(monitor, 5000);
        assertNotNull(replacement);
        assertNotSame(activity, replacement);
        activity = replacement;
        instrumentation.waitForIdleSync();
        runTestOnUiThread(() -> {
            for (Probe popup : popups) {
                assertTrue(popup.isDismiss());
                assertNull(popup.dialog);
                assertNull(popup.popupInfo);
                assertFalse(popup.isAttachedToWindow());
                assertEquals("create beforeShow show ", popup.events.toString());
            }
        });
    }

    public void testFinishBeforeAttach() throws Throwable {
        runTestOnUiThread(() -> {
            Probe dialog = new Probe(activity, false);
            Probe view = new Probe(activity, true);
            dialog.show();
            view.show();
            Runnable first = pending(dialog);
            Runnable second = pending(view);
            activity.finish();
            first.run();
            second.run();
            assertTrue(dialog.isDismiss());
            assertTrue(view.isDismiss());
            assertNull(dialog.dialog);
            assertNull(view.getParent());
        });
    }
}
