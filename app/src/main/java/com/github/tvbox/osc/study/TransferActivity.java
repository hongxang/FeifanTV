package com.github.tvbox.osc.study;

import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import me.jessyan.autosize.utils.AutoSizeUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * v2.1.142：传输频道——查看家长后台推送的文件，OK 一键装 APK。
 */
public class TransferActivity extends BaseActivity {
    private LinearLayout rows;
    private TextView empty;
    private JSONArray files;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_transfer;
    }

    @Override
    protected void init() {
        rows = findViewById(R.id.transferRows);
        empty = findViewById(R.id.transferEmpty);
        setQr();
        files = StudyStore.get().listTransfer();
        buildList();
    }

    /** v2.1.143：右上角二维码=家长后台地址，家长扫码直达登录页 */
    private void setQr() {
        ImageView qr = findViewById(R.id.transferQr);
        if (qr == null) return;
        android.graphics.Bitmap b = StudyQr.qr(StudyStore.get().panelUrl(), 220);
        if (b != null) qr.setImageBitmap(b);
    }

    private void buildList() {
        rows.removeAllViews();
        if (files == null || files.length() == 0) {
            empty.setVisibility(View.VISIBLE);
            String addr = StudyStore.get().panelUrl();
            empty.setText("还没有推送的文件\n请家长用手机 / 电脑浏览器打开\n" + addr + "\n登录后推送 APK 或文件");
            return;
        }
        empty.setVisibility(View.GONE);
        for (int i = 0; i < files.length(); i++) {
            final JSONObject item = files.optJSONObject(i);
            if (item == null) continue;
            final String id = item.optString("id");
            final String ext = item.optString("ext");
            TextView row = new TextView(this);
            row.setText(item.optString("name", "") + "   (" + fmtSize(item.optLong("size")) + ")");
            row.setTextSize(16);
            row.setTextColor(0xFFE6EEF5);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackgroundResource(R.drawable.shape_source_series_focus);
            row.setFocusable(true);
            row.setFocusableInTouchMode(false);
            row.setOnClickListener(v -> onPick(id, ext));
            rows.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        View first = rows.getChildAt(0);
        if (first != null) first.requestFocus();
    }

    private void onPick(String id, String ext) {
        File f = StudyStore.get().transferFile(id, ext);
        if (!f.exists()) {
            toast("文件不存在");
            return;
        }
        if ("apk".equalsIgnoreCase(ext)) {
            StudyInstaller.install(this, f, null);
        } else {
            toast("「" + f.getName() + "」不是 APK，仅支持安装安装包");
        }
    }

    private String fmtSize(long b) {
        if (b < 1024) return b + "B";
        if (b < 1048576) return String.format("%.1fKB", b / 1024.0);
        return String.format("%.1fMB", b / 1048576.0);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private int dp(float v) { return AutoSizeUtils.dp2px(this, v); }
}