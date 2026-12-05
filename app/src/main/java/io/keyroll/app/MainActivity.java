package io.keyroll.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.keyroll.app.core.History;
import io.keyroll.app.core.RollEngine;
import io.keyroll.app.core.Vault;
import io.keyroll.app.ui.NeonPanel;
import io.keyroll.app.ui.QrView;

public class MainActivity extends Activity implements NeonPanel.Listener {

    private static final int REQ_PICK_ENC = 101;
    private static final int REQ_SAVE_ENC = 102;
    private static final int REQ_PICK_DEC = 103;
    private static final int REQ_SAVE_DEC = 104;
    private static final long MAX_FILE = 48L * 1024 * 1024;

    private NeonPanel panel;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private History history;

    private char[] pass;
    private byte[] master;
    private byte[] windowKey;
    private long windowKeyFor = -1;
    private long defaultTtl = 0;

    private String pendingName;
    private byte[] pendingBlob;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor("#05070D"));
        getWindow().setNavigationBarColor(Color.parseColor("#05070D"));

        history = new History(this);
        panel = new NeonPanel(this);
        panel.setListener(this);
        setContentView(panel);
        for (String l : history.all()) { panel.addLog(l); break; }

        ui.post(tick);
        panel.addLog("roll engine online · 等待主口令");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(tick);
        io.shutdownNow();
        if (pass != null) java.util.Arrays.fill(pass, '\0');
    }

    // ------------------------------------------------------------------ ticker

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshKey();
            ui.postDelayed(this, 500);
        }
    };

    private void refreshKey() {
        long now = System.currentTimeMillis() / 1000L;
        long win = RollEngine.windowOf(now);
        int left = RollEngine.secsLeftInWindow(now);
        float frac = left / (float) RollEngine.WINDOW_SECS;
        if (master == null) {
            panel.setKey("00000000000000000000000000000000", "----", 0, 0, 0f, false);
            return;
        }
        if (windowKey == null || windowKeyFor != win) {
            windowKeyFor = win;
            windowKey = RollEngine.windowKey(master, win);
        }
        panel.setKey(RollEngine.liveKey(windowKey, now),
                RollEngine.windowCode(windowKey, win), win, left, frac, true);
    }

    // ------------------------------------------------------------------ actions

    @Override
    public void onAction(int which) {
        if (which == NeonPanel.A_ENCRYPT) askPass(this::chooseTtl);
        else if (which == NeonPanel.A_DECRYPT) askPass(this::pickForDecrypt);
        else if (which == NeonPanel.A_SHARE) askPass(this::showKeyCard);
        else showLog();
    }

    private void chooseTtl() {
        final String[] items = {"永久可用 · permanent", "5 分钟 · 5 minutes", "1 小时 · 1 hour", "24 小时 · 24 hours"};
        final long[] ttls = {0, 300, 3600, 86400};
        AlertDialog dlg = styled(new AlertDialog.Builder(this)
                .setTitle("时效锁 / key window lock")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        defaultTtl = ttls[which];
                        panel.addLog("时效锁设置为 " + items[which]);
                        pickFiles();
                    }
                })).create();
        dlg.show();
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_ENC);
        } catch (Exception e) {
            fail("没有可用的文件选择器");
        }
    }

    private void pickForDecrypt() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_PICK_DEC);
        } catch (Exception e) {
            fail("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) {
            panel.setBusy(false, null, 0);
            panel.addLog("操作已取消");
            return;
        }
        if (req == REQ_PICK_ENC) {
            List<Uri> uris = collect(data);
            if (uris.isEmpty()) {
                panel.addLog("未选择文件");
                return;
            }
            startEncrypt(uris);
        } else if (req == REQ_PICK_DEC) {
            Uri u = data.getData();
            if (u != null) startDecrypt(u);
        } else if (req == REQ_SAVE_ENC || req == REQ_SAVE_DEC) {
            final Uri u = data.getData();
            final byte[] blob = pendingBlob;
            if (u == null || blob == null) return;
            final String label = pendingName;
            io.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        OutputStream os = getContentResolver().openOutputStream(u, "wt");
                        os.write(blob);
                        os.flush();
                        os.close();
                        pendingBlob = null;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                panel.setBusy(false, null, 0);
                                panel.addLog("已写出 " + label + " · " + (blob.length / 1024) + " KB");
                                history.add("写出 " + label);
                            }
                        });
                    } catch (Exception e) {
                        fail("写入失败: " + msg(e));
                    }
                }
            });
        }
    }

    private List<Uri> collect(Intent data) {
        List<Uri> out = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) out.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            out.add(data.getData());
        }
        return out;
    }

    // ------------------------------------------------------------------ encrypt

    private void startEncrypt(final List<Uri> uris) {
        panel.setBusy(true, "读取文件 / reading", 0f);
        final long ttl = defaultTtl;
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    List<byte[]> datas = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    long total = 0;
                    for (Uri u : uris) {
                        byte[] b = readAll(u);
                        total += b.length;
                        if (total > MAX_FILE) throw new IOException("超过 48MB 上限");
                        datas.add(b);
                        names.add(nameOf(u));
                    }
                    byte[] plain;
                    String outName;
                    if (datas.size() == 1) {
                        plain = datas.get(0);
                        outName = names.get(0);
                    } else {
                        plain = Vault.zip(datas, names);
                        outName = "keyroll-bundle-" + (System.currentTimeMillis() / 1000L) + ".zip";
                    }
                    byte[] blob = Vault.encrypt(plain, outName, pass, ttl,
                            System.currentTimeMillis() / 1000L, new Vault.Progress() {
                                @Override
                                public void onProgress(final float f) {
                                    ui.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            panel.setBusy(true, "滚动加密 / rolling cipher", f);
                                        }
                                    });
                                }
                            });
                    pendingBlob = blob;
                    pendingName = outName + ".kroll";
                    final String logName = outName;
                    final int kb = blob.length / 1024;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            panel.setBusy(false, null, 0);
                            panel.addLog("密封 " + logName + " → " + kb + " KB · " + uris.size() + " 个文件");
                            history.add("密封 " + logName + " (" + kb + "KB)");
                            saveDocument(pendingName, REQ_SAVE_ENC);
                        }
                    });
                } catch (Exception e) {
                    fail("加密失败: " + msg(e));
                }
            }
        });
    }

    // ------------------------------------------------------------------ decrypt

    private void startDecrypt(final Uri u) {
        panel.setBusy(true, "读取容器 / reading", 0f);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] blob = readAll(u);
                    Vault.Meta m = Vault.peek(blob);
                    final long now = System.currentTimeMillis() / 1000L;
                    if (m.isExpired(now)) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                panel.setBusy(false, null, 0);
                                expiredDialog();
                            }
                        });
                        return;
                    }
                    final String outName = m.name;
                    final byte[] plain = Vault.decrypt(blob, pass, now, new Vault.Progress() {
                        @Override
                        public void onProgress(final float f) {
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    panel.setBusy(true, "滚动解密 / replaying roll", f);
                                }
                            });
                        }
                    }, null);
                    pendingBlob = plain;
                    pendingName = outName;
                    final int kb = plain.length / 1024;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            panel.setBusy(false, null, 0);
                            panel.addLog("解锁 " + outName + " · " + kb + " KB");
                            history.add("解锁 " + outName);
                            saveDocument(outName, REQ_SAVE_DEC);
                        }
                    });
                } catch (Vault.VaultException e) {
                    if (e.code == Vault.E_BADPASS) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                panel.setBusy(false, null, 0);
                                panel.addLog("口令不匹配 · 拒绝解锁");
                                history.add("解锁失败：口令不匹配");
                                styled(new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("密钥不匹配")
                                        .setMessage("主口令或实时密钥与容器不匹配，拒绝解密。")
                                        .setPositiveButton("知道了", null)).show();
                            }
                        });
                    } else {
                        fail("解密失败: " + e.getMessage());
                    }
                } catch (Exception e) {
                    fail("解密失败: " + msg(e));
                }
            }
        });
    }

    private void expiredDialog() {
        panel.addLog("✖ 密钥窗口已关闭 · 内容不可恢复");
        history.add("拒解：窗口已关闭");
        styled(new AlertDialog.Builder(this)
                .setTitle("密钥窗口已关闭")
                .setMessage("这个容器的时效锁已经到期。\n滚动密钥已经滚过该窗口，内容按设计不可再恢复。")
                .setPositiveButton("明白", null)).show();
    }

    // ------------------------------------------------------------------ dialogs

    private void showKeyCard() {
        if (master == null) {
            panel.addLog("先设置主口令");
            return;
        }
        long now = System.currentTimeMillis() / 1000L;
        long win = RollEngine.windowOf(now);
        byte[] wk = RollEngine.windowKey(master, win);
        final String code = RollEngine.windowCode(wk, win);
        final String live = RollEngine.liveKey(wk, now);
        final String payload = "KEYROLL1|W=" + win + "|K=" + code;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(14), dp(14), dp(6));

        QrView qr = new QrView(this);
        qr.setCode(payload);
        box.addView(qr, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)));

        TextView t = new TextView(this);
        t.setText("窗口码 / WINDOW CODE\n" + code + "\n\n实时密钥 / LIVE KEY\n" + live
                + "\n\n在另一台设备输入这段窗口码即可对齐同一把密钥。");
        t.setTextColor(0xFF9FE8FF);
        t.setTextSize(12f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(10), 0, dp(4));
        box.addView(t);

        AlertDialog d = styled(new AlertDialog.Builder(this).setTitle("实时密钥 / live key")
                .setView(box).setPositiveButton("关闭", null)).create();
        d.show();
        history.add("查看实时密钥 W=" + win);
    }

    private void showLog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        List<String> all = history.all();
        StringBuilder sb = new StringBuilder();
        if (all.isEmpty()) sb.append("暂无记录");
        for (String l : all) sb.append(l).append('\n');
        t.setText(sb.toString());
        t.setTextColor(0xFF9FE8FF);
        t.setTextSize(11.5f);
        t.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));

        styled(new AlertDialog.Builder(this).setTitle("运行日志 / blackbox")
                .setView(box)
                .setPositiveButton("关闭", null)
                .setNeutralButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        history.clear();
                        panel.addLog("日志已清空");
                    }
                })).show();
    }

    private void askPass(final Runnable then) {
        if (pass != null) {
            then.run();
            return;
        }
        final EditText et = new EditText(this);
        et.setHint("主口令 / passphrase");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setTextColor(0xFFEAFDFF);
        et.setHintTextColor(0xFF37697F);
        et.setBackgroundColor(0xFF0B1620);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(16), dp(10), dp(16), 0);
        box.addView(et);

        AlertDialog d = styled(new AlertDialog.Builder(this)
                .setTitle("设置主口令")
                .setView(box)
                .setPositiveButton("激活密钥引擎", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        char[] p = et.getText().toString().toCharArray();
                        if (p.length < 6) {
                            panel.addLog("口令太短（≥6 位）");
                            return;
                        }
                        deriveMaster(p, then);
                    }
                })
                .setNegativeButton("取消", null)).create();
        d.show();
    }

    private void deriveMaster(final char[] p, final Runnable then) {
        panel.setBusy(true, "派生主密钥 / PBKDF2-120K", 0f);
        io.execute(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                final byte[] mk = RollEngine.masterKey(p, "keyroll-session-v1".getBytes(), Vault.ITERATIONS);
                final long ms = System.currentTimeMillis() - t0;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        pass = p;
                        master = mk;
                        windowKey = null;
                        panel.setBusy(false, null, 0);
                        refreshKey();
                        panel.addLog("密钥引擎就绪 · " + ms + "ms");
                        history.add("密钥引擎就绪");
                        if (then != null) then.run();
                    }
                });
            }
        });
    }

    private AlertDialog.Builder styled(AlertDialog.Builder b) {
        return b;
    }

    private void fail(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                panel.setBusy(false, null, 0);
                panel.addLog("✖ " + msg);
                history.add("错误：" + msg);
                styled(new AlertDialog.Builder(MainActivity.this)
                        .setTitle("操作失败")
                        .setMessage(msg)
                        .setPositiveButton("关闭", null)).show();
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    private void saveDocument(String name, int req) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, Vault.sanitize(name));
        startActivityForResult(i, req);
    }

    private byte[] readAll(Uri u) throws IOException {
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new IOException("无法读取该文件");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_FILE) {
                in.close();
                throw new IOException("文件超过 48MB 上限");
            }
            bos.write(buf, 0, n);
        }
        in.close();
        return bos.toByteArray();
    }

    private String nameOf(Uri u) {
        Cursor c = null;
        try {
            c = getContentResolver().query(u, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String s = c.getString(idx);
                    if (s != null && !s.isEmpty()) return s;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String s = u.getLastPathSegment();
        return s == null ? "file.bin" : s;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String msg(Throwable t) {
        String s = t.getMessage();
        return s == null ? t.getClass().getSimpleName() : s;
    }
}
