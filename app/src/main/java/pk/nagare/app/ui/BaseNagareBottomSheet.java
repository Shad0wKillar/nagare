package pk.nagare.app.ui;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

/**
 * Shared Modal Bottom Sheet base class preventing double IME/nav-bar padding, status-bar clipping,
 * collapsed-state traps, and Snackbars hiding behind the dialog window across API 26-36.
 */
public abstract class BaseNagareBottomSheet extends BottomSheetDialogFragment {

    @Nullable
    protected NagareHost host;
    @Nullable
    private View.OnLayoutChangeListener coordinatorLayoutListener = null;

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

    @Override
    public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog) {
            BottomSheetDialog dialog = (BottomSheetDialog) getDialog();
            BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            behavior.setSkipCollapsed(true);
            behavior.setDraggable(true);

            // Clamp maxHeight via root window insets (avoids CoordinatorLayout.setFitsSystemWindows wiping listeners)
            View coordinator = dialog.findViewById(com.google.android.material.R.id.coordinator);
            if (coordinator != null) {
                int topGapPx = NagareUiUtils.dp(coordinator.getContext(), 8);
                Runnable applyMaxHeight = () -> {
                    int h = coordinator.getHeight();
                    if (h > 0) {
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
                    }
                };
                if (coordinatorLayoutListener != null) {
                    coordinator.removeOnLayoutChangeListener(coordinatorLayoutListener);
                }
                coordinatorLayoutListener = (v, l, t, r, b, ol, ot, or, ob) -> applyMaxHeight.run();
                coordinator.addOnLayoutChangeListener(coordinatorLayoutListener);
                coordinator.post(applyMaxHeight);
            }
        }
    }

    /**
     * Applies single-source bottom padding for navigationBars | ime on [targetView]
     * and optionally notifies [imeListener] whenever IME visibility changes.
     */
    protected void applySheetBottomInsets(
            @NonNull View targetView,
            int baseBottomDp,
            @Nullable ImeVisibilityListener imeListener
    ) {
        int baseBottomPx = NagareUiUtils.dp(targetView.getContext(), baseBottomDp);
        final Boolean[] lastImeVisible = {null};
        ViewCompat.setOnApplyWindowInsetsListener(targetView, (v, insets) -> {
            boolean imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            Insets bottom = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.ime()
            );
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(v);
            int rootNavBottom = rootInsets != null
                    ? rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    : 0;
            int effectiveBottom = Math.max(bottom.bottom, rootNavBottom);
            int nextBottom = baseBottomPx + effectiveBottom;
            if (v.getPaddingBottom() != nextBottom) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), nextBottom);
            }
            if (imeListener != null && (lastImeVisible[0] == null || lastImeVisible[0] != imeVisible)) {
                lastImeVisible[0] = imeVisible;
                imeListener.onImeVisibilityChanged(imeVisible);
            }
            return insets;
        });
        ViewCompat.requestApplyInsets(targetView);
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

    protected void showSheetMessage(@NonNull String message) {
        View root = getView();
        if (root != null && isAdded()) {
            NagareUiUtils.showSnackbar(root, message);
        } else if (host != null) {
            host.showMessage(message);
        }
    }

    public interface ImeVisibilityListener {
        void onImeVisibilityChanged(boolean visible);
    }
}
