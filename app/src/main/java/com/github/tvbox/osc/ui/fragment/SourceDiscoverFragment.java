package com.github.tvbox.osc.ui.fragment;

import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.DiffUtil;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.SourceDiscover;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import java.util.ArrayList;
import java.util.List;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * 老洪影视·自动搜源管理页
 * 移植自老洪聚合器影视模块：手动搜源 / 自动更新天数 / 上游订阅同步 / 订阅管理 / 更新日志
 */
public class SourceDiscoverFragment extends BaseLazyFragment {
    private TextView tvDiscoverState;
    private TextView tvAutoDays;
    private TextView tvSubCount;
    private TextView tvLiveCount;
    private TextView tvAutoDiscoverEnable;
    private TextView tvUseGuovinLive;
    private TextView tvLiveSubCount;

    private static final int[] DAYS_OPTIONS = {0, 1, 3, 7, 30};
    private static final String[] DAYS_NAMES = {"关闭", "1 天一次", "3 天一次", "7 天一次", "30 天一次"};

    private final Handler pollHandler = new Handler();
    private final Runnable pollRun = new Runnable() {
        @Override
        public void run() {
            refreshState();
            if (SourceDiscover.running) {
                pollHandler.postDelayed(this, 2000);
            }
        }
    };

    public static SourceDiscoverFragment newInstance() {
        return new SourceDiscoverFragment().setArguments();
    }

    public SourceDiscoverFragment setArguments() {
        return this;
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_source_discover;
    }

    @Override
    protected void init() {
        tvDiscoverState = findViewById(R.id.tvDiscoverState);
        tvAutoDays = findViewById(R.id.tvAutoDays);
        tvSubCount = findViewById(R.id.tvSubCount);
        tvLiveCount = findViewById(R.id.tvLiveCount);
        tvAutoDiscoverEnable = findViewById(R.id.tvAutoDiscoverEnable);
        tvUseGuovinLive = findViewById(R.id.tvUseGuovinLive);
        tvLiveSubCount = findViewById(R.id.tvLiveSubCount);
        refreshAutoDiscoverEnable();
        refreshState();
        initDays();
        findViewById(R.id.llDiscoverNow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (SourceDiscover.startManual(mActivity)) {
                    toast("已启动搜源，后台运行中");
                    pollHandler.removeCallbacks(pollRun);
                    pollHandler.post(pollRun);
                }
            }
        });
        findViewById(R.id.llAutoDays).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                int cur = Hawk.get(HawkConfig.AUTO_UPDATE_SOURCE_DAYS, 3);
                int idx = 0;
                for (int i = 0; i < DAYS_OPTIONS.length; i++) {
                    if (DAYS_OPTIONS[i] == cur) {
                        idx = i;
                        break;
                    }
                }
                idx = (idx + 1) % DAYS_OPTIONS.length;
                Hawk.put(HawkConfig.AUTO_UPDATE_SOURCE_DAYS, DAYS_OPTIONS[idx]);
                initDays();
                toast(DAYS_OPTIONS[idx] == 0 ? "已关闭自动更新源" : "已设为" + DAYS_NAMES[idx]);
            }
        });
        findViewById(R.id.llSyncUpstream).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (SourceDiscover.running) {
                    toast("搜源进行中，请等本次完成后再同步");
                    return;
                }
                toast("正在拉取上游订阅清单…");
                SourceDiscover.syncUpstream(mActivity, new SourceDiscover.SyncUpstreamCallback() {
                    @Override
                    public void onResult(boolean ok, String msg) {
                        toast(msg);
                        if (ok) {
                            pollHandler.removeCallbacks(pollRun);
                            pollHandler.post(pollRun);
                        }
                    }
                });
            }
        });
        findViewById(R.id.llSubManage).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showSubManage();
            }
        });
        findViewById(R.id.llUpdateLog).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showUpdateLog();
            }
        });
        findViewById(R.id.llImportSub).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showInputSub("导入单条订阅");
            }
        });
        findViewById(R.id.llLiveManage).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showLiveManage();
            }
        });
        // 菲凡TV v1.4.2：独立的重置频道列表开关（不依赖弹窗，直接点击生效）
        findViewById(R.id.llResetLiveGroups).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                SourceDiscover.resetLiveGroups();
                toast("频道列表已重置，请点直播查看最新列表");
                refreshState();
            }
        });
        // 菲凡TV v1.4.5：直播源地址管理（地址可增删改，不用改程序）
        findViewById(R.id.llLiveSubUrls).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showLiveSubManage();
            }
        });
        // 菲凡TV v1.4.4：内置Guovin高质量直播源开关
        findViewById(R.id.llUseGuovinLive).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                boolean cur = Hawk.get(HawkConfig.USE_GUOVIN_LIVE, true);
                Hawk.put(HawkConfig.USE_GUOVIN_LIVE, !cur);
                refreshUseGuovinLive();
                toast(!cur ? "已开启内置Guovin直播源（搜源时自动加入）" : "已关闭内置Guovin直播源");
            }
        });
        findViewById(R.id.llAutoDiscoverEnable).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                boolean cur = Hawk.get(HawkConfig.AUTO_DISCOVER_ENABLE, true);
                Hawk.put(HawkConfig.AUTO_DISCOVER_ENABLE, !cur);
                refreshAutoDiscoverEnable();
                toast(!cur ? "已开启启动自动搜源" : "已关闭启动自动搜源");
            }
        });
    }

    private void refreshAutoDiscoverEnable() {
        if (tvAutoDiscoverEnable != null) {
            boolean on = Hawk.get(HawkConfig.AUTO_DISCOVER_ENABLE, true);
            tvAutoDiscoverEnable.setText(on ? "已开启" : "已关闭");
        }
    }

    private void refreshUseGuovinLive() {
        if (tvUseGuovinLive != null) {
            boolean on = Hawk.get(HawkConfig.USE_GUOVIN_LIVE, true);
            tvUseGuovinLive.setText(on ? "已开启" : "已关闭");
        }
    }

    private void initDays() {
        int days = Hawk.get(HawkConfig.AUTO_UPDATE_SOURCE_DAYS, 3);
        String name = days <= 0 ? "关闭" : days + " 天一次";
        tvAutoDays.setText(name);
    }

    private void refreshState() {
        if (tvDiscoverState != null) {
            tvDiscoverState.setText(SourceDiscover.stateText(mActivity));
        }
        if (tvSubCount != null) {
            List<SourceDiscover.Sub> subs = SourceDiscover.getSubs();
            int active = 0;
            for (SourceDiscover.Sub s : subs) {
                if (s.isActive) active++;
            }
            tvSubCount.setText(subs.size() + " 个(" + active + " 启用)");
        }
        if (tvLiveCount != null) {
            int lives = SourceDiscover.getFoundLives().size();
            tvLiveCount.setText(lives + " 个");
        }
        refreshUseGuovinLive();
        if (tvLiveSubCount != null) {
            tvLiveSubCount.setText(SourceDiscover.getLiveSubUrls().size() + " 个");
        }
    }

    /** 订阅管理：点击启停 / 添加订阅 / 恢复内置 */
    private void showSubManage() {
        final List<SourceDiscover.Sub> subs = SourceDiscover.getSubs();
        final List<String> names = new ArrayList<>();
        for (SourceDiscover.Sub s : subs) {
            names.add((s.isActive ? "" : "[已停用] ") + s.label + "\n" + s.url);
        }
        names.add("＋ 添加订阅…");
        names.add("↺ 恢复内置 19 个订阅");
        SelectDialog<String> dialog = new SelectDialog<>(mActivity);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), 1));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip("订阅管理（点击启停）");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                if (value.startsWith("＋")) {
                    dialog.dismiss();
                    showInputSub("添加订阅");
                    return;
                }
                if (value.startsWith("↺")) {
                    dialog.dismiss();
                    SourceDiscover.resetSubs();
                    toast("已恢复内置订阅");
                    refreshState();
                    return;
                }
                if (pos < subs.size()) {
                    SourceDiscover.Sub s = subs.get(pos);
                    s.isActive = !s.isActive;
                    SourceDiscover.saveSubs(subs);
                    toast((s.isActive ? "已启用：" : "已停用：") + s.label);
                    dialog.dismiss();
                    refreshState();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, names, 0);
        dialog.show();
    }

    /** 输入订阅地址（添加后立即对该订阅搜源） */
    private void showInputSub(String tip) {
        final EditText input = new EditText(mActivity);
        input.setTextColor(Color.WHITE);
        input.setHint("http(s):// 订阅地址");
        input.setHintTextColor(0x80FFFFFF);
        AlertDialog dlg = new AlertDialog.Builder(mActivity)
                .setTitle(tip)
                .setView(input)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String url = input.getText().toString().trim();
                        if (!url.matches("(?i)^https?://.+")) {
                            toast("无效的订阅地址");
                            return;
                        }
                        // 添加进订阅列表（label 取域名）
                        List<SourceDiscover.Sub> subs = SourceDiscover.getSubs();
                        String label = url.replaceFirst("(?i)^https?://", "");
                        int cut = label.indexOf('/');
                        if (cut > 0) label = label.substring(0, cut);
                        boolean exists = false;
                        for (SourceDiscover.Sub s : subs) {
                            if (s.url.equals(url)) {
                                exists = true;
                                s.isActive = true;
                                break;
                            }
                        }
                        if (!exists) subs.add(new SourceDiscover.Sub(label, url, true));
                        SourceDiscover.saveSubs(subs);
                        toast("已添加订阅，开始搜源…");
                        SourceDiscover.importSub(mActivity, url);
                        pollHandler.removeCallbacks(pollRun);
                        pollHandler.post(pollRun);
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0xE6000000));
        }
        dlg.show();
    }

    /** 直播源地址管理：点击删除某地址，底部可添加新地址/恢复默认 */
    private void showLiveSubManage() {
        final List<String> urls = SourceDiscover.getLiveSubUrls();
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            names.add((i + 1) + ". " + urls.get(i));
        }
        names.add("＋ 添加直播源地址…");
        names.add("↺ 恢复默认地址（Guovin）");
        SelectDialog<String> dialog = new SelectDialog<>(mActivity);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), 1));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip("直播源地址（点击删除，搜源时自动拉取检测）");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                if (pos == urls.size()) {
                    // 添加新地址
                    dialog.dismiss();
                    showInputLiveUrl();
                    return;
                }
                if (pos == urls.size() + 1) {
                    // 恢复默认
                    dialog.dismiss();
                    SourceDiscover.resetLiveSubUrls();
                    toast("已恢复默认地址");
                    refreshState();
                    return;
                }
                // 点击已有地址 = 删除
                if (pos >= 0 && pos < urls.size()) {
                    String removed = urls.remove(pos);
                    SourceDiscover.saveLiveSubUrls(urls);
                    toast("已删除：" + removed.substring(0, Math.min(40, removed.length())));
                    dialog.dismiss();
                    refreshState();
                    // 重新打开看剩余的
                    showLiveSubManage();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, names, -1);
        dialog.show();
    }

    /** 输入新直播源地址（m3u/txt） */
    private void showInputLiveUrl() {
        final EditText input = new EditText(mActivity);
        input.setTextColor(Color.WHITE);
        input.setHint("http(s):// m3u或txt地址");
        input.setHintTextColor(0x80FFFFFF);
        AlertDialog dlg = new AlertDialog.Builder(mActivity)
                .setTitle("添加直播源地址")
                .setView(input)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String url = input.getText().toString().trim();
                        if (!url.matches("(?i)^https?://.+")) {
                            toast("无效的地址");
                            return;
                        }
                        List<String> urls = SourceDiscover.getLiveSubUrls();
                        if (!urls.contains(url)) {
                            urls.add(url);
                            SourceDiscover.saveLiveSubUrls(urls);
                            toast("已添加，下次搜源自动检测");
                        } else {
                            toast("地址已存在");
                        }
                        refreshState();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0xE6000000));
        }
        dlg.show();
    }

    /** 直播源管理：点击应用，首项可重置频道列表 */
    private void showLiveManage() {
        final List<SourceDiscover.FoundLive> lives = SourceDiscover.getFoundLives();
        if (lives.isEmpty()) {
            toast("尚未搜到直播源，请先搜源");
            return;
        }
        String curLive = Hawk.get(HawkConfig.LIVE_URL, "");
        final List<String> names = new ArrayList<>();
        for (SourceDiscover.FoundLive l : lives) {
            String mark = l.url.equals(curLive) ? "√ " : "";
            names.add(mark + l.name + "\n" + l.url);
        }
        SelectDialog<String> dialog = new SelectDialog<>(mActivity);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), 1));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip("直播源管理（" + lives.size() + " 个｜点击应用）长按可重置列表");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                if (pos >= 0 && pos < lives.size()) {
                    SourceDiscover.FoundLive l = lives.get(pos);
                    SourceDiscover.applyLive(l.url);
                    // 应用新直播源后自动重置频道列表
                    SourceDiscover.resetLiveGroups();
                    toast("已应用直播源：" + l.name + "，频道列表已更新");
                    dialog.dismiss();
                    refreshState();
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, names, -1); // -1 = 不默认选中任何项，避免"选中项点击不触发"的 bug
        // 长按列表区域 = 重置频道列表（绕过 SelectDialog 的点击限制）
        list.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                dialog.dismiss();
                SourceDiscover.resetLiveGroups();
                toast("频道列表已重置，请点直播查看最新列表");
                refreshState();
                return true;
            }
        });
        dialog.show();
    }

    /** 更新日志（最近 10 条） */
    private void showUpdateLog() {
        List<SourceDiscover.LogEntry> logs = SourceDiscover.getUpdateLogs();
        final List<String> lines = new ArrayList<>();
        if (logs != null) {
            for (int i = 0; i < Math.min(logs.size(), 10); i++) {
                SourceDiscover.LogEntry l = logs.get(i);
                lines.add(l.summary() + "\n耗时 " + l.duration + " 秒 · 订阅失败 " + l.failedSubs + " 个");
            }
        }
        if (lines.isEmpty()) lines.add("暂无更新记录");
        SelectDialog<String> dialog = new SelectDialog<>(mActivity);
        TvRecyclerView list = dialog.findViewById(R.id.list);
        list.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), 1));
        ConstraintLayout clRoot = dialog.findViewById(R.id.cl_root);
        ViewGroup.LayoutParams clp = clRoot.getLayoutParams();
        clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 700);
        clRoot.setLayoutParams(clp);
        dialog.setTip("更新日志（保留最近 50 条）");
        dialog.setAdapter(list, new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                dialog.dismiss();
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, new DiffUtil.ItemCallback<String>() {
            @Override
            public boolean areItemsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }

            @Override
            public boolean areContentsTheSame(String oldItem, String newItem) {
                return oldItem.equals(newItem);
            }
        }, lines, 0);
        dialog.show();
    }

    private void toast(String s) {
        try {
            Toast.makeText(mActivity, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onFragmentResume() {
        super.onFragmentResume();
        refreshState();
        pollHandler.removeCallbacks(pollRun);
        if (SourceDiscover.running) {
            pollHandler.post(pollRun);
        }
    }

    @Override
    protected void onFragmentPause() {
        super.onFragmentPause();
        pollHandler.removeCallbacks(pollRun);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        pollHandler.removeCallbacks(pollRun);
    }
}
