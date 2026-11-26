package local.present;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The list of presentations on the TV, with the upload address and PIN. */
public final class MainActivity extends Activity {
    private static final int BG = 0xFF0F1115;
    private static final int CARD = 0xFF1A1D24;
    private static final int ACCENT = 0xFF2F6FED;
    private static final int MUTED = 0xFF9AA2B1;

    private LinearLayout items;
    private TextView address;
    private TextView empty;
    private String focusedId;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(52), dp(36), dp(52), dp(20));

        TextView title = text("Present", 38, 0xFFFFFFFF, true);
        address = text("", 18, MUTED, false);
        address.setPadding(dp(12), dp(4), dp(12), dp(18));
        title.setPadding(dp(12), 0, dp(12), 0);

        empty = text("No presentations yet. Open the address above in a browser on a computer on this "
                + "network, enter the PIN and drop in an .html or .zip file.", 22, MUTED, false);
        empty.setPadding(dp(12), dp(12), dp(12), 0);

        items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setClipChildren(false); // the focused card grows a little past its slot
        ScrollView scroll = new ScrollView(this);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(items);

        TextView hint = text("OK  start        Hold OK  delete        ←  →  change slide        Back  leave the presentation", 16, 0xFF6B7280, false);
        hint.setPadding(dp(12), dp(12), dp(12), 0);

        column.addView(title);
        column.addView(address);
        column.addView(empty);
        column.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        column.addView(hint);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.addView(column);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        App.get().library = this;
        refresh();
    }

    @Override
    protected void onPause() {
        App app = App.get();
        if (app.library == this) app.library = null;
        super.onPause();
    }

    /** Called after an upload: show the new deck selected, ready for OK. */
    void focusOn(String id) {
        focusedId = id;
        refresh();
    }

    void refresh() {
        App app = App.get();
        String ip = App.address();
        SpannableStringBuilder line = new SpannableStringBuilder();
        if (ip == null) {
            line.append("No network connection");
        } else if (app.port == 0) {
            line.append("Starting the upload page…");
        } else {
            line.append("Upload from a computer on this network:   ");
            bright(line, "http://" + ip + (app.port == 80 ? "" : ":" + app.port));
            line.append("      PIN   ");
            bright(line, app.pin);
        }
        List<Decks.Deck> all = app.decks.list();
        long used = 0;
        for (Decks.Deck d : all) used += d.size;
        line.append("\nPresentations use ").append(size(used)).append(" of the TV's storage; ")
                .append(size(getFilesDir().getUsableSpace())).append(" free.");
        address.setText(line);

        List<Decks.Deck> decks = all;
        String keep = focusedId;
        items.removeAllViews();
        View focus = null;
        for (Decks.Deck d : decks) {
            View v = item(d);
            items.addView(v);
            if (d.id.equals(keep)) focus = v;
        }
        empty.setVisibility(decks.isEmpty() ? View.VISIBLE : View.GONE);
        if (focus == null && items.getChildCount() > 0) focus = items.getChildAt(0);
        if (focus != null) focus.requestFocus();
    }

    private View item(Decks.Deck d) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(26), dp(16), dp(26), dp(16));
        v.setFocusable(true);
        v.setClickable(true);

        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, rounded(ACCENT));
        bg.addState(new int[]{}, rounded(CARD));
        v.setBackground(bg);

        TextView name = text(d.name, 24, 0xFFFFFFFF, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        String when = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(d.modified));
        TextView meta = text(size(d.size) + "   ·   " + when, 15, 0xFFC9D2E3, false);
        meta.setPadding(0, dp(2), 0, 0);
        v.addView(name);
        v.addView(meta);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        v.setLayoutParams(lp);

        v.setOnClickListener(x -> startActivity(PlayerActivity.intent(this, d.id)));
        v.setOnLongClickListener(x -> {
            confirmDelete(d);
            return true;
        });
        v.setOnFocusChangeListener((x, has) -> {
            if (has) focusedId = d.id;
            float s = has ? 1.02f : 1f;
            x.animate().scaleX(s).scaleY(s).setDuration(120).start();
        });
        return v;
    }

    /** Hold OK on a deck: delete it from the TV to free its space, after a confirmation. */
    private void confirmDelete(Decks.Deck d) {
        new AlertDialog.Builder(this)
                .setTitle("Delete \u201c" + d.name + "\u201d?")
                .setMessage("It is removed from the TV and frees " + size(d.size) + ". Upload it again to get it back.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Delete", (dialog, which) -> {
                    App app = App.get();
                    if (app.decks.delete(d.id)) {
                        app.deleted(d.id);
                        Toast.makeText(this, "Deleted " + d.name, Toast.LENGTH_SHORT).show();
                    }
                    if (d.id.equals(focusedId)) focusedId = null;
                    refresh();
                })
                .show()
                .getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    private static void bright(SpannableStringBuilder b, String s) {
        int start = b.length();
        b.append(s);
        b.setSpan(new ForegroundColorSpan(0xFFFFFFFF), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new StyleSpan(Typeface.BOLD), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static String size(long bytes) {
        if (bytes < 1_000_000) return Math.max(1, Math.round(bytes / 1000.0)) + " KB";
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0);
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
