package com.lxj.xpopup.core;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.ViewParent;

import androidx.annotation.RestrictTo;

import com.lxj.xpopup.enums.PopupStatus;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Main-thread work owned by one popup. A dismissal starts a separate phase. */
@RestrictTo(RestrictTo.Scope.LIBRARY)
public final class PopupTasks {
    private final BasePopupView popup;
    private final ArrayList<Task> pending = new ArrayList<>();
    private final ArrayList<ValueAnimator> animators = new ArrayList<>();
    private int generation;

    PopupTasks(BasePopupView popup) {
        this.popup = popup;
    }

    private static BasePopupView owner(View view) {
        while (view != null && !(view instanceof BasePopupView)) {
            ViewParent parent = view.getParent();
            view = parent instanceof View ? (View) parent : null;
        }
        return (BasePopupView) view;
    }

    // Some widgets and animators can also be used outside a popup.
    public static void post(View view, Runnable action) {
        BasePopupView owner = owner(view);
        if (owner == null) view.post(action);
        else owner.tasks.enqueue(view, action, 0);
    }

    public static void track(View view, ValueAnimator animator) {
        BasePopupView owner = owner(view);
        if (owner != null) owner.tasks.animators.add(animator);
    }

    int generation() {
        return generation;
    }

    boolean isCurrent(int token) {
        return token == generation && popup.isShow() && popup.hasValidHost();
    }

    // Framework and image-loader callbacks are not always cancellable.
    public static final class Token {
        private final WeakReference<BasePopupView> owner;
        private final int generation;

        public Token(View view) {
            BasePopupView popup = owner(view);
            owner = popup == null ? null : new WeakReference<>(popup);
            generation = popup == null ? 0 : popup.tasks.generation;
        }

        public boolean isValid() {
            if (owner == null) return true;
            BasePopupView popup = owner.get();
            return popup != null && popup.tasks.isCurrent(generation);
        }
    }

    void schedule(Runnable action, long delay) {
        enqueue(null, action, delay);
    }

    private void enqueue(View view, Runnable action, long delay) {
        if (!popup.isShow() || popup.popupInfo == null) return;
        Task task = new Task(view, action);
        pending.add(task);
        boolean posted = view != null ? view.post(task) : popup.handler.postDelayed(task, delay);
        if (!posted) pending.remove(task);
    }

    void remove(Runnable action) {
        for (int i = pending.size() - 1; i >= 0; i--) {
            if (pending.get(i).action == action) pending.remove(i).cancel();
        }
    }

    void cancelAll() {
        generation++;
        for (Task task : pending) task.cancel();
        pending.clear();
        while (!animators.isEmpty()) animators.remove(animators.size() - 1).cancel();
    }

    private final class Task implements Runnable {
        final View host;
        final Runnable action;

        Task(View host, Runnable action) {
            this.host = host;
            this.action = action;
        }

        void cancel() {
            if (host != null) host.removeCallbacks(this);
            else popup.handler.removeCallbacks(this);
        }

        @Override public void run() {
            // A callback already dequeued before cancellation must also be inert.
            if (!pending.remove(this) || popup.popupStatus == PopupStatus.Dismiss) return;
            if (!popup.hasValidHost()) {
                popup.destroy();
                return;
            }
            action.run();
        }
    }
}
