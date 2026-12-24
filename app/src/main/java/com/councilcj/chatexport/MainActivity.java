package com.councilcj.chatexport;

import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public class MainActivity extends AppCompatActivity {
    static final String[] FORMATS = {"html", "json", "csv", "txt"};
    static class Opt {
        int count = 0; boolean oldestFirst = true;
        Set<String> formats = new LinkedHashSet<>(Collections.singleton("html"));
        Opt copy() { Opt o = new Opt(); o.count = count; o.oldestFirst = oldestFirst; o.formats = new LinkedHashSet<>(formats); return o; }
        public String toString() { return (count == 0 ? "All messages" : "Latest " + count) + ", " + (oldestFirst ? "oldest first" : "newest first") + ", " + String.join("/", formats).toUpperCase(); }
    }

    String token; boolean account, busy;
    int step;
    JSONObject me;
    JSONArray guilds = new JSONArray(), dms = new JSONArray();
    final Map<String, String> names = new HashMap<>();
    final Set<String> pickedDms = new LinkedHashSet<>(), pickedGuilds = new LinkedHashSet<>(), skipped = new HashSet<>();
    final Map<String, Opt> opts = new HashMap<>(); // keyed by DM, server or channel id
    final Map<String, JSONArray> channels = new HashMap<>();
    LinearLayout page;
    TextView status;
    ExtendedFloatingActionButton fab;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            public void handleOnBackPressed() {
                if (busy) return;
                if (step == 0) finish(); else show(step - 1);
            }
        });
        show(0);
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    TextView text(ViewGroup p, String s, int size) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setPadding(0, dp(6), 0, dp(6));
        p.addView(t);
        return t;
    }

    LinearLayout card(ViewGroup p) {
        MaterialCardView c = new MaterialCardView(this);
        c.setRadius(dp(28));
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(12), dp(16), dp(12));
        c.addView(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        p.addView(c, lp);
        return l;
    }

    MaterialButton button(ViewGroup p, String s, Runnable r) {
        MaterialButton b = new MaterialButton(this);
        b.setText(s);
        b.setOnClickListener(v -> r.run());
        p.addView(b);
        return b;
    }

    void action(String label, Runnable r) {
        fab.setText(label);
        fab.setVisibility(View.VISIBLE);
        fab.setOnClickListener(v -> { if (!busy) r.run(); });
    }

    void show(int s) {
        step = s;
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        ScrollView scroll = new ScrollView(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(20), dp(20), dp(110));
        scroll.addView(page);
        root.addView(scroll);
        fab = new ExtendedFloatingActionButton(this);
        fab.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(dp(20), dp(20), dp(20), dp(20));
        root.addView(fab, lp);
        setContentView(root);
        text(page, new String[]{"Sign in", "Is this you?", "What to export", "Summary"}[s], 36);
        status = text(page, "Step " + (s + 1) + " of 4", 14);
        if (s == 0) signIn(); else if (s == 1) confirm(); else if (s == 2) picker(); else summary();
    }

    <T> void run(Callable<T> work, Consumer<T> done) {
        busy = true;
        status.setText("Loading...");
        new Thread(() -> {
            try {
                T result = work.call();
                runOnUiThread(() -> { busy = false; status.setText(""); done.accept(result); });
            } catch (Exception e) {
                runOnUiThread(() -> { busy = false; status.setText("Failed: " + e.getMessage()); });
            }
        }).start();
    }

    String api(String path) throws Exception {
        while (true) {
            HttpURLConnection h = (HttpURLConnection) new URL("https://discord.com/api/v10" + path).openConnection();
            h.setRequestProperty("Authorization", account ? token : "Bot " + token);
            if (!account) h.setRequestProperty("User-Agent", "DiscordBot (https://github.com/councilcj, 1.0)");
            h.setConnectTimeout(20000); h.setReadTimeout(30000);
            int code = h.getResponseCode();
            if (code == 429) {
                String w = h.getHeaderField("Retry-After");
                Thread.sleep(w == null ? 5000 : (long) (Double.parseDouble(w) * 1000) + 250);
                continue;
            }
            if (code != 200) throw new IOException("Discord returned " + code);
            try (Scanner s = new Scanner(h.getInputStream(), "UTF-8")) { return s.useDelimiter("\\A").next(); }
        }
    }

    ImageView image(ViewGroup p, String url) {
        ImageView v = new ImageView(this);
        v.setBackgroundResource(android.R.drawable.sym_def_app_icon);
        p.addView(v, new LinearLayout.LayoutParams(dp(40), dp(40)));
        if (url != null) new Thread(() -> {
            try (InputStream in = new URL(url).openStream()) {
                android.graphics.Bitmap bm = BitmapFactory.decodeStream(in);
                runOnUiThread(() -> { v.setBackground(null); v.setImageBitmap(bm); });
            } catch (IOException ignored) { }
        }).start();
        return v;
    }

    void signIn() {
        EditText t = new EditText(this);
        t.setHint("Token");
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout c = card(page);
        c.addView(t);
        MaterialCheckBox own = new MaterialCheckBox(this);
        own.setText("Account token (against Discord's terms, ban risk)");
        own.setChecked(account);
        c.addView(own);
        action("Next", () -> {
            token = t.getText().toString().trim();
            account = own.isChecked();
            if (token.isEmpty()) return;
            run(() -> new JSONObject(api("/users/@me")), u -> {
                me = u;
                pickedDms.clear(); pickedGuilds.clear(); skipped.clear(); opts.clear(); channels.clear();
                show(1);
            });
        });
    }

    void confirm() {
        LinearLayout c = card(page);
        String id = me.optString("id");
        String avatar = me.isNull("avatar") ? null : "https://cdn.discordapp.com/avatars/" + id + "/" + me.optString("avatar") + ".png?size=128";
        image(c, avatar);
        text(c, me.isNull("global_name") ? me.optString("username") : me.optString("global_name"), 26);
        text(c, "@" + me.optString("username") + "\nUser ID: " + id + "\nCreated: "
                + new java.text.SimpleDateFormat("d MMM yyyy").format(new Date((Long.parseLong(id) >> 22) + 1420070400000L)), 16);
        text(page, "Swipe right for yes, left for no", 14);
        LinearLayout row = new LinearLayout(this);
        page.addView(row);
        button(row, "No", () -> show(0));
        button(row, "Yes", this::load);
        View card = (View) c.getParent();
        float[] x = {0};
        card.setOnTouchListener((v, e) -> {
            if (busy) return true;
            float dx = e.getRawX() - x[0];
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { x[0] = e.getRawX(); v.getParent().requestDisallowInterceptTouchEvent(true); }
            else if (a == MotionEvent.ACTION_MOVE) { v.setTranslationX(dx); v.setRotation(dx / 60); }
            else {
                v.animate().translationX(0).rotation(0);
                if (a == MotionEvent.ACTION_UP && Math.abs(dx) > v.getWidth() / 3f) { if (dx > 0) load(); else show(0); }
            }
            return true;
        });
    }

    void load() {
        if (busy) return;
        run(() -> {
            guilds = new JSONArray(api("/users/@me/guilds"));
            dms = account ? new JSONArray(api("/users/@me/channels")) : new JSONArray();
            return true;
        }, ok -> show(2));
    }

    LinearLayout section(String title) {
        LinearLayout c = card(page);
        TextView head = text(c, "›", 24);
        head.setText("›  " + title);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(View.GONE);
        c.addView(body);
        head.setOnClickListener(v -> {
            boolean open = body.getVisibility() == View.GONE;
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            head.setText((open ? "⌄  " : "›  ") + title);
        });
        return body;
    }

    MaterialCheckBox row(ViewGroup p, String id, String name, Set<String> set, String icon, Runnable hold) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        MaterialCheckBox box = new MaterialCheckBox(this);
        box.setChecked(set.contains(id));
        box.setContentDescription(name);
        box.setOnCheckedChangeListener((v, on) -> { if (on) set.add(id); else set.remove(id); });
        r.addView(box);
        if (icon != null) image(r, icon.isEmpty() ? null : icon);
        TextView t = text(r, name, 17);
        t.setPadding(dp(12), dp(14), 0, dp(14));
        r.setOnClickListener(v -> box.toggle());
        r.setOnLongClickListener(v -> { hold.run(); return true; });
        p.addView(r);
        return box;
    }

    void picker() {
        text(page, "Tap to select. Press and hold for settings.", 14);
        LinearLayout s = section("Servers");
        for (int i = 0; i < guilds.length(); i++) {
            JSONObject g = guilds.optJSONObject(i);
            String id = g.optString("id"), name = g.optString("name");
            names.put(id, name);
            row(s, id, name, pickedGuilds, g.isNull("icon") ? "" : "https://cdn.discordapp.com/icons/" + id + "/" + g.optString("icon") + ".png?size=96",
                    () -> settings(id, name, opt(id, null), () -> pickChannels(id)));
        }
        LinearLayout d = section("DMs");
        if (!account) text(d, "Bot tokens can't list DMs.", 14);
        for (int i = 0; i < dms.length(); i++) {
            JSONObject dm = dms.optJSONObject(i);
            String id = dm.optString("id"), name = dm.isNull("name") ? "" : dm.optString("name");
            JSONArray who = dm.optJSONArray("recipients");
            if (name.isEmpty() && who != null)
                for (int j = 0; j < who.length(); j++) name += (j > 0 ? ", " : "") + who.optJSONObject(j).optString("username");
            names.put(id, name);
            String n = name;
            row(d, id, n, pickedDms, null, () -> settings(id, n, opt(id, null), null));
        }
        action("Next", () -> {
            if (pickedDms.isEmpty() && pickedGuilds.isEmpty()) status.setText("Select at least one.");
            else show(3);
        });
    }

    Opt opt(String id, String parent) {
        Opt o = opts.get(id);
        if (o == null) o = parent == null ? null : opts.get(parent);
        return o == null ? new Opt() : o;
    }

    void settings(String id, String title, Opt current, Runnable channelList) {
        Opt o = current.copy();
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(24), 0, dp(24), 0);
        EditText n = new EditText(this);
        n.setHint("How many messages (blank = all)");
        n.setInputType(InputType.TYPE_CLASS_NUMBER);
        if (o.count > 0) n.setText(String.valueOf(o.count));
        l.addView(n);
        RadioGroup order = new RadioGroup(this);
        RadioButton down = new RadioButton(this), up = new RadioButton(this);
        down.setText("First to last (top to down)"); up.setText("Last to first (down to top)");
        down.setId(View.generateViewId()); up.setId(View.generateViewId());
        order.addView(down); order.addView(up);
        order.check(o.oldestFirst ? down.getId() : up.getId());
        l.addView(order);
        LinearLayout chips = new LinearLayout(this);
        List<Chip> list = new ArrayList<>();
        for (String f : FORMATS) {
            Chip chip = new Chip(this);
            chip.setText(f.toUpperCase()); chip.setCheckable(true); chip.setChecked(o.formats.contains(f));
            list.add(chip); chips.addView(chip);
        }
        Chip all = new Chip(this);
        all.setText("All");
        all.setOnClickListener(v -> { for (Chip c : list) c.setChecked(true); });
        chips.addView(all);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(chips);
        l.addView(hs);
        Runnable save = () -> {
            try { o.count = Integer.parseInt(n.getText().toString()); } catch (NumberFormatException e) { o.count = 0; }
            o.oldestFirst = order.getCheckedRadioButtonId() == down.getId();
            o.formats.clear();
            for (int i = 0; i < FORMATS.length; i++) if (list.get(i).isChecked()) o.formats.add(FORMATS[i]);
            if (o.formats.isEmpty()) o.formats.add("html");
            opts.put(id, o);
        };
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(this).setTitle(title).setView(sv)
                .setPositiveButton("Save", (d, w) -> save.run()).setNegativeButton("Cancel", null);
        if (channelList != null) b.setNeutralButton("Channels", (d, w) -> { save.run(); channelList.run(); });
        b.show();
    }

    JSONArray textChannels(String guild) throws Exception {
        JSONArray all = new JSONArray(api("/guilds/" + guild + "/channels")), out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            int type = all.getJSONObject(i).getInt("type");
            if (type == 0 || type == 2 || type == 5) out.put(all.get(i));
        }
        return out;
    }

    void pickChannels(String guild) {
        if (busy) return;
        run(() -> textChannels(guild), list -> {
            channels.put(guild, list);
            LinearLayout l = new LinearLayout(this);
            l.setOrientation(LinearLayout.VERTICAL);
            Set<String> on = new HashSet<>();
            for (int i = 0; i < list.length(); i++) if (!skipped.contains(list.optJSONObject(i).optString("id"))) on.add(list.optJSONObject(i).optString("id"));
            for (int i = 0; i < list.length(); i++) {
                String id = list.optJSONObject(i).optString("id"), name = "#" + list.optJSONObject(i).optString("name");
                names.put(id, name);
                row(l, id, name, on, null, () -> settings(id, name, opt(id, guild), null));
            }
            ScrollView sv = new ScrollView(this);
            sv.addView(l);
            new MaterialAlertDialogBuilder(this).setTitle("Channels (hold for settings)").setView(sv).setPositiveButton("Done", (d, w) -> {
                for (int i = 0; i < list.length(); i++) {
                    String id = list.optJSONObject(i).optString("id");
                    if (on.contains(id)) skipped.remove(id); else skipped.add(id);
                }
                pickedGuilds.add(guild);
                show(2);
            }).show();
        });
    }

    void summary() {
        for (String g : pickedGuilds) {
            LinearLayout c = card(page);
            text(c, names.get(g), 20);
            text(c, opt(g, null).toString(), 14);
            JSONArray list = channels.get(g);
            if (list == null) text(c, "Entire server", 14);
            else for (int i = 0; i < list.length(); i++) {
                String id = list.optJSONObject(i).optString("id");
                if (!skipped.contains(id)) text(c, names.get(id) + ": " + opt(id, g), 14);
            }
        }
        for (String d : pickedDms) {
            LinearLayout c = card(page);
            text(c, names.get(d), 20);
            text(c, opt(d, null).toString(), 14);
        }
        action("Export", () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1));
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || me == null || step != 3) return;
        Uri tree = data.getData();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        run(() -> {
            Uri dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            int[] n = {0, 0}; // saved, failed
            for (String d : pickedDms) export(dir, d, names.get(d), opt(d, null), n);
            for (String g : pickedGuilds) {
                JSONArray list = textChannels(g);
                for (int i = 0; i < list.length(); i++) {
                    String id = list.getJSONObject(i).getString("id");
                    if (!skipped.contains(id)) export(dir, id, names.get(g) + " " + list.getJSONObject(i).getString("name"), opt(id, g), n);
                }
            }
            return "Saved " + n[0] + " chats, " + n[1] + " failed or had no access.";
        }, msg -> status.setText(msg));
    }

    void export(Uri dir, String id, String name, Opt o, int[] n) {
        try {
            runOnUiThread(() -> status.setText("Exporting " + name));
            List<JSONObject> msgs = new ArrayList<>();
            String before = "";
            int max = o.count == 0 ? Integer.MAX_VALUE : o.count;
            while (msgs.size() < max) {
                int limit = Math.min(100, max - msgs.size());
                JSONArray p = new JSONArray(api("/channels/" + id + "/messages?limit=" + limit + before));
                for (int i = 0; i < p.length(); i++) msgs.add(p.getJSONObject(i));
                Thread.sleep(1000);
                if (p.length() < limit) break;
                before = "&before=" + p.getJSONObject(p.length() - 1).getString("id");
            }
            if (o.oldestFirst) Collections.reverse(msgs);
            for (String f : o.formats) {
                String mime = f.equals("html") ? "text/html" : f.equals("json") ? "application/json" : f.equals("csv") ? "text/csv" : "text/plain";
                Uri file = DocumentsContract.createDocument(getContentResolver(), dir, mime, name.replaceAll("[^\\p{L}\\p{N} _-]", "_") + " " + id + "." + f);
                try (Writer w = new OutputStreamWriter(getContentResolver().openOutputStream(file), StandardCharsets.UTF_8)) { write(w, f, msgs); }
            }
            n[0]++;
        } catch (Exception e) { n[1]++; }
    }

    void write(Writer w, String f, List<JSONObject> msgs) throws Exception {
        if (f.equals("json")) { w.write(new JSONArray(msgs).toString(2)); return; }
        if (f.equals("html")) w.write("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><style>p{white-space:pre-wrap;overflow-wrap:anywhere;font-family:sans-serif}</style>\n");
        if (f.equals("csv")) w.write("time,author,content,attachments\n");
        for (JSONObject m : msgs) {
            String who = m.getJSONObject("author").getString("username"), when = m.getString("timestamp"), body = m.optString("content"), files = "";
            JSONArray a = m.getJSONArray("attachments");
            for (int i = 0; i < a.length(); i++) files += a.getJSONObject(i).getString("url") + " ";
            if (f.equals("html")) w.write("<p><b>" + esc(who) + "</b> <small>" + esc(when) + "</small><br>" + esc(body) + "<br>" + esc(files) + "</p>\n");
            else if (f.equals("csv")) w.write(csv(when) + "," + csv(who) + "," + csv(body) + "," + csv(files) + "\n");
            else w.write("[" + when + "] " + who + ": " + body + " " + files + "\n");
        }
    }

    static String csv(String s) {
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0) s = "'" + s; // no spreadsheet formulas
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }
}
