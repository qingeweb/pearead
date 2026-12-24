package com.pearead.lite;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;

/** 墨水屏对话框：纯白底、纯黑字、纯黑 1px 框线，无 Holo 灰底与阴影。 */
final class InkDialog extends AlertDialog.Builder {
    InkDialog(Context context) {
        super(context, R.style.InkDialog);
    }

    @Override public InkDialog setTitle(CharSequence title) { super.setTitle(title); return this; }
    @Override public InkDialog setTitle(int titleId) { super.setTitle(titleId); return this; }
    @Override public InkDialog setMessage(CharSequence message) { super.setMessage(message); return this; }
    @Override public InkDialog setView(View view) { super.setView(view); return this; }
    @Override public InkDialog setCancelable(boolean flag) { super.setCancelable(flag); return this; }
    @Override public InkDialog setItems(CharSequence[] items, android.content.DialogInterface.OnClickListener listener) {
        super.setItems(items, listener); return this;
    }
    @Override public InkDialog setItems(int itemsId, android.content.DialogInterface.OnClickListener listener) {
        super.setItems(itemsId, listener); return this;
    }
    @Override public InkDialog setSingleChoiceItems(CharSequence[] items, int checkedItem,
            android.content.DialogInterface.OnClickListener listener) {
        super.setSingleChoiceItems(items, checkedItem, listener); return this;
    }
    @Override public InkDialog setPositiveButton(CharSequence text, android.content.DialogInterface.OnClickListener listener) {
        super.setPositiveButton(text, listener); return this;
    }
    @Override public InkDialog setNegativeButton(CharSequence text, android.content.DialogInterface.OnClickListener listener) {
        super.setNegativeButton(text, listener); return this;
    }
    @Override public InkDialog setNeutralButton(CharSequence text, android.content.DialogInterface.OnClickListener listener) {
        super.setNeutralButton(text, listener); return this;
    }

    @Override
    public AlertDialog show() {
        AlertDialog dialog = super.show();
        InkUI.styleDialog(dialog);
        return dialog;
    }
}
