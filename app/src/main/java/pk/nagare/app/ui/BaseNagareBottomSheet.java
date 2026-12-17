package pk.nagare.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.Layout;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputLayout;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared Modal Bottom Sheet base class preventing double IME/nav-bar padding, status-bar clipping,
 * collapsed-state traps, hidden EditTexts behind the keyboard, and mid-screen clipped Snackbars.
 */
public abstract class BaseNagareBottomSheet extends BottomSheetDialogFragment {

    @Nullable
    protected NagareHost host;

    @Nullable private View.OnLayoutChangeListener coordinatorLayoutListener;
    @Nullable private NestedScrollView managedScrollView;
    @Nullable private ImeVisibilityListener managedImeListener;
    @Nullable private ViewTreeObserver.OnGlobalFocusChangeListener focusChangeListener;
    @Nullable private Runnable pendingScrollRunnable;
    @Nullable private Runnable pendingSheetMessageRunnable;
    @Nullable private Boolean lastImeVisible;
    private int lastImeBottomPx = 0;
    private final Map<EditText, View> scrollCompanionByField = new HashMap<>();

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof NagareHost) {
            host = (NagareHost) context;
        }
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        BottomSheetDialog dialog = (BottomSheetDialog) super.onCreateDialog(savedInstanceState);
        Window window = dialog.getWindow();
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false);
            window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            );
        }
        return dialog;
    }

    /**
     * Call in onViewCreated() for every sheet with scrollable content / EditText fields.
     * - Applies navBar | IME bottom padding to design_bottom_sheet (never the inner scroll child),
     *   shrinking the scroll viewport strictly above the keyboard.
     * - Automatically scrolls whichever EditText is focused into full view on IME open/resize,
     *   focus change, actionNext, and multi-line text/height growth.
     */
    protected void configureSheetKeyboard(
            @Nullable NestedScrollView scrollView,
            @Nullable ImeVisibilityListener imeListener
    ) {
        managedScrollView = scrollView;
        managedImeListener = imeListener;
        if (scrollView != null) {
            attachAutoScrollToEditTexts(scrollView);
            attachFocusChangeAutoScroll(scrollView);
        }
    }

    /**
     * Registers a dynamically added EditText inside [managedScrollView] for auto-scrolling on typing/growth.
     */
    protected void registerDynamicEditText(@NonNull EditText editText) {
        if (managedScrollView != null) {
            attachAutoScrollToEditTexts(editText);
        }
    }

    /**
     * Optional: pair an EditText with a companion view directly below it (e.g. an inline Save/Pay button)
     * so focusing that EditText scrolls both the field and its button into view above the keyboard.
     */
    protected void pairFieldWithCompanion(@NonNull EditText field, @NonNull View companionBelow) {
        scrollCompanionByField.put(field, companionBelow);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!(getDialog() instanceof BottomSheetDialog)) return;
        BottomSheetDialog dialog = (BottomSheetDialog) getDialog();
        BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
        behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        behavior.setSkipCollapsed(true);
        behavior.setDraggable(true);

        View coordinator = dialog.findViewById(com.google.android.material.R.id.coordinator);
        FrameLayout designBottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        View sheetRoot = getView();

        if (coordinator != null) {
            int topGapPx = NagareUiUtils.dp(coordinator.getContext(), 8);
            Runnable applyMaxHeight = () -> {
                int h = coordinator.getHeight();
                if (h <= 0) return;
                WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(coordinator);
                int topInset = rootInsets != null
                        ? rootInsets.getInsets(
                                WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout()
                        ).top
                        : 0;
                int maxH = Math.max(NagareUiUtils.dp(coordinator.getContext(), 280), h - topInset - topGapPx);
                if (behavior.getMaxHeight() != maxH) {
                    behavior.setMaxHeight(maxH);
                }
            };
            if (coordinatorLayoutListener != null) {
                coordinator.removeOnLayoutChangeListener(coordinatorLayoutListener);
            }
            coordinatorLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> applyMaxHeight.run();
            coordinator.addOnLayoutChangeListener(coordinatorLayoutListener);
            coordinator.post(applyMaxHeight);
        }

        // Apply single-source navBar | IME bottom padding to design_bottom_sheet so
        // NestedScrollView / ConstraintLayout shrinks strictly ABOVE the keyboard.
        if (sheetRoot != null && designBottomSheet != null) {
            ViewCompat.setOnApplyWindowInsetsListener(sheetRoot, (v, insets) -> {
                boolean imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
                Insets imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime());
                Insets bottom = insets.getInsets(
                        WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.ime()
                );
                WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(v);
                int rootNavBottom = rootInsets != null
                        ? rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                        : 0;
                int effectiveBottom = Math.max(bottom.bottom, rootNavBottom);

                if (designBottomSheet.getPaddingBottom() != effectiveBottom) {
                    designBottomSheet.setPadding(
                            designBottomSheet.getPaddingLeft(),
                            designBottomSheet.getPaddingTop(),
                            designBottomSheet.getPaddingRight(),
                            effectiveBottom
                    );
                }

                boolean imeChanged = lastImeVisible == null || lastImeVisible != imeVisible;
                boolean imeHeightChanged = imeInsets.bottom != lastImeBottomPx;
                lastImeVisible = imeVisible;
                lastImeBottomPx = imeInsets.bottom;

                if (managedImeListener != null && imeChanged) {
                    managedImeListener.onImeVisibilityChanged(imeVisible);
                }
                if (imeVisible && (imeChanged || imeHeightChanged)) {
                    scheduleScrollFocusedFieldIntoView();
                }
                return insets;
            });

            // Re-verify focused field visibility once the IME slide animation finishes (API 30+).
            ViewCompat.setWindowInsetsAnimationCallback(
                    sheetRoot,
                    new WindowInsetsAnimationCompat.Callback(
                            WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE
                    ) {
                        @NonNull
                        @Override
                        public WindowInsetsCompat onProgress(
                                @NonNull WindowInsetsCompat insets,
                                @NonNull List<WindowInsetsAnimationCompat> runningAnimations
                        ) {
                            return insets;
                        }

                        @Override
                        public void onEnd(@NonNull WindowInsetsAnimationCompat animation) {
                            if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0
                                    && isImeCurrentlyVisible(sheetRoot)) {
                                scheduleScrollFocusedFieldIntoView();
                            }
                        }
                    }
            );
            ViewCompat.requestApplyInsets(sheetRoot);
        }
    }

    private void attachAutoScrollToEditTexts(@NonNull View view) {
        if (view instanceof EditText) {
            final EditText editText = (EditText) view;
            editText.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (editText.hasFocus()) {
                        scheduleScrollFocusedFieldIntoView(editText);
                    }
                }
            });
            editText.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (editText.hasFocus() && (b - t) != (ob - ot)) {
                    scheduleScrollFocusedFieldIntoView(editText);
                }
            });
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                attachAutoScrollToEditTexts(group.getChildAt(i));
            }
        }
    }

    private void attachFocusChangeAutoScroll(@NonNull NestedScrollView scrollView) {
        if (focusChangeListener != null && scrollView.getViewTreeObserver().isAlive()) {
            scrollView.getViewTreeObserver().removeOnGlobalFocusChangeListener(focusChangeListener);
        }
        focusChangeListener = (oldFocus, newFocus) -> {
            if (newFocus instanceof EditText && isDescendantOf(newFocus, scrollView)) {
                scheduleScrollFocusedFieldIntoView((EditText) newFocus);
            }
        };
        scrollView.getViewTreeObserver().addOnGlobalFocusChangeListener(focusChangeListener);
    }

    protected void scheduleScrollFocusedFieldIntoView() {
        if (managedScrollView == null) return;
        View focused = managedScrollView.findFocus();
        if (focused instanceof EditText) {
            scheduleScrollFocusedFieldIntoView((EditText) focused);
        }
    }

    protected void scheduleScrollFocusedFieldIntoView(@NonNull EditText editText) {
        if (managedScrollView == null) return;
        final NestedScrollView sv = managedScrollView;
        if (pendingScrollRunnable != null) {
            sv.removeCallbacks(pendingScrollRunnable);
        }
        pendingScrollRunnable = () -> {
            if (!isAdded() || managedScrollView == null || !editText.isAttachedToWindow()) return;
            scrollEditTextIntoSight(sv, editText);
        };
        sv.post(pendingScrollRunnable);
    }

    private void scrollEditTextIntoSight(@NonNull NestedScrollView scrollView, @NonNull EditText editText) {
        View target = findEnclosingTextInputLayout(editText, scrollView);
        if (target == null) target = editText;

        Rect rect = new Rect();
        target.getDrawingRect(rect);
        scrollView.offsetDescendantRectToMyCoords(target, rect);

        View companion = scrollCompanionByField.get(editText);
        int desiredTop = rect.top;
        int desiredBottom = rect.bottom;

        int viewportHeight = scrollView.getHeight() - scrollView.getPaddingTop() - scrollView.getPaddingBottom();
        if (viewportHeight <= 0) return;

        int topMargin = NagareUiUtils.dp(scrollView.getContext(), 12);
        int bottomMargin = NagareUiUtils.dp(scrollView.getContext(), 20);
        int usableHeight = viewportHeight - topMargin - bottomMargin;

        if (companion != null && companion.getVisibility() == View.VISIBLE && isDescendantOf(companion, scrollView)) {
            Rect cRect = new Rect();
            companion.getDrawingRect(cRect);
            scrollView.offsetDescendantRectToMyCoords(companion, cRect);
            if (cRect.bottom - desiredTop <= usableHeight) {
                desiredBottom = Math.max(desiredBottom, cRect.bottom);
            }
        }

        // For multi-line EditTexts taller than usableHeight, guarantee the active cursor line is visible.
        if (desiredBottom - desiredTop > usableHeight) {
            Layout layout = editText.getLayout();
            int sel = editText.getSelectionStart();
            if (layout != null && sel >= 0) {
                int line = layout.getLineForOffset(Math.min(sel, editText.length()));
                Rect etRect = new Rect();
                editText.getDrawingRect(etRect);
                scrollView.offsetDescendantRectToMyCoords(editText, etRect);
                int contentTop = etRect.top + editText.getTotalPaddingTop() - editText.getScrollY();
                desiredTop = contentTop + layout.getLineTop(line);
                desiredBottom = contentTop + layout.getLineBottom(line);
            }
        }

        scrollRectIntoViewport(scrollView, desiredTop, desiredBottom, topMargin, bottomMargin, viewportHeight);
    }

    /**
     * Scrolls any error TextView or newly expanded section into full sight without stealing EditText focus.
     */
    protected void scrollViewIntoSight(@NonNull NestedScrollView scrollView, @NonNull View target) {
        scrollView.post(() -> {
            if (!isAdded() || !target.isAttachedToWindow() || target.getVisibility() != View.VISIBLE) return;
            Rect rect = new Rect();
            target.getDrawingRect(rect);
            scrollView.offsetDescendantRectToMyCoords(target, rect);
            int viewportHeight = scrollView.getHeight() - scrollView.getPaddingTop() - scrollView.getPaddingBottom();
            if (viewportHeight <= 0) return;
            scrollRectIntoViewport(
                    scrollView,
                    rect.top,
                    rect.bottom,
                    NagareUiUtils.dp(scrollView.getContext(), 12),
                    NagareUiUtils.dp(scrollView.getContext(), 16),
                    viewportHeight
            );
        });
    }

    private static void scrollRectIntoViewport(
            @NonNull NestedScrollView scrollView,
            int desiredTop,
            int desiredBottom,
            int topMargin,
            int bottomMargin,
            int viewportHeight
    ) {
        int currentScrollY = scrollView.getScrollY();
        int visibleTop = currentScrollY + topMargin;
        int visibleBottom = currentScrollY + viewportHeight - bottomMargin;

        int targetScrollY = currentScrollY;
        if (desiredBottom > visibleBottom) {
            targetScrollY = desiredBottom - (viewportHeight - bottomMargin);
        } else if (desiredTop < visibleTop) {
            targetScrollY = desiredTop - topMargin;
        }

        View child = scrollView.getChildCount() > 0 ? scrollView.getChildAt(0) : null;
        if (child != null) {
            int maxScroll = Math.max(0, child.getHeight() - viewportHeight);
            targetScrollY = Math.max(0, Math.min(targetScrollY, maxScroll));
        }

        if (targetScrollY != currentScrollY) {
            scrollView.smoothScrollTo(0, targetScrollY);
        }
    }

    @Nullable
    private static View findEnclosingTextInputLayout(@NonNull View view, @NonNull View stopAt) {
        ViewParent parent = view.getParent();
        while (parent instanceof View && parent != stopAt) {
            if (parent instanceof TextInputLayout) {
                return (View) parent;
            }
            parent = parent.getParent();
        }
        return null;
    }

    private static boolean isDescendantOf(@NonNull View child, @NonNull View ancestor) {
        ViewParent p = child.getParent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    protected boolean isImeCurrentlyVisible(@Nullable View view) {
        if (view == null) return false;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(view);
        return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
    }

    protected void hideKeyboard(@Nullable View view) {
        if (view == null || !isAdded()) return;
        Dialog d = getDialog();
        Window win = d != null ? d.getWindow() : null;
        if (win != null) {
            new WindowInsetsControllerCompat(win, view).hide(WindowInsetsCompat.Type.ime());
        }
        InputMethodManager imm = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    /**
     * Clean exit for sheets that save and close:
     * 1) Hide IME first, 2) Dismiss sheet, 3) Show host Snackbar anchored above bottomNav.
     */
    protected void dismissWithMessage(@NonNull String message) {
        NagareHost h = host;
        hideKeyboard(getView());
        dismissAllowingStateLoss();
        if (h != null) {
            h.showMessage(message);
        }
    }

    protected void dismissWithUndoMessage(@NonNull String message, @NonNull Runnable onUndo) {
        NagareHost h = host;
        hideKeyboard(getView());
        dismissAllowingStateLoss();
        if (h != null) {
            h.showUndoMessage(message, onUndo);
        }
    }

    /**
     * In-sheet Snackbar for actions that keep the sheet open.
     * Hides the keyboard first and waits briefly if IME was open so the Snackbar
     * never spawns mid-screen over a collapsing keyboard.
     */
    protected void showSheetMessage(@NonNull String message) {
        View root = getView();
        if (root == null || !isAdded()) {
            if (host != null) host.showMessage(message);
            return;
        }
        boolean hadIme = isImeCurrentlyVisible(root);
        if (hadIme) {
            hideKeyboard(root);
        }
        if (pendingSheetMessageRunnable != null) {
            root.removeCallbacks(pendingSheetMessageRunnable);
        }
        pendingSheetMessageRunnable = () -> {
            if (!isAdded() || getView() == null) return;
            Dialog d = getDialog();
            View container = (d instanceof BottomSheetDialog)
                    ? d.findViewById(com.google.android.material.R.id.coordinator)
                    : null;
            if (container == null) container = getView();
            Snackbar sb = NagareUiUtils.buildSnackbar(container, message, null, null, null);
            sb.setGestureInsetBottomIgnored(true);
            View sbView = sb.getView();
            // Override default insets listener so BaseTransientBottomBar never double-adds navBottom
            // or jumps mid-screen if IME hide animation is still finishing.
            ViewCompat.setOnApplyWindowInsetsListener(sbView, (v, insets) -> insets);
            WindowInsetsCompat ri = ViewCompat.getRootWindowInsets(container);
            int navBottom = ri != null
                    ? ri.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    : 0;
            ViewGroup.LayoutParams lp = sbView.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.bottomMargin = NagareUiUtils.dp(container.getContext(), 12) + navBottom;
                sbView.setLayoutParams(mlp);
            }
            sb.show();
        };
        if (hadIme) {
            root.postDelayed(pendingSheetMessageRunnable, 180);
        } else {
            root.post(pendingSheetMessageRunnable);
        }
    }

    @Override
    public void onDestroyView() {
        if (managedScrollView != null) {
            if (pendingScrollRunnable != null) {
                managedScrollView.removeCallbacks(pendingScrollRunnable);
            }
            if (focusChangeListener != null && managedScrollView.getViewTreeObserver().isAlive()) {
                managedScrollView.getViewTreeObserver().removeOnGlobalFocusChangeListener(focusChangeListener);
            }
        }
        View root = getView();
        if (root != null && pendingSheetMessageRunnable != null) {
            root.removeCallbacks(pendingSheetMessageRunnable);
        }
        Dialog d = getDialog();
        if (d instanceof BottomSheetDialog && coordinatorLayoutListener != null) {
            View coordinator = d.findViewById(com.google.android.material.R.id.coordinator);
            if (coordinator != null) {
                coordinator.removeOnLayoutChangeListener(coordinatorLayoutListener);
            }
        }
        coordinatorLayoutListener = null;
        focusChangeListener = null;
        pendingScrollRunnable = null;
        pendingSheetMessageRunnable = null;
        managedScrollView = null;
        managedImeListener = null;
        lastImeVisible = null;
        lastImeBottomPx = 0;
        scrollCompanionByField.clear();
        super.onDestroyView();
    }

    public interface ImeVisibilityListener {
        void onImeVisibilityChanged(boolean visible);
    }
}
