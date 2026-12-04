package com.bridge.filt3r;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.VpnService;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedDispatcher;
import com.google.android.material.snackbar.Snackbar;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.widget.FrameLayout;
import android.widget.EditText;

import androidx.dynamicanimation.animation.DynamicAnimation;

import com.bridge.filt3r.core.backup.BackupChanges;
import com.bridge.filt3r.core.util.AppId;
import com.bridge.filt3r.core.backup.BackupFormat;
import com.bridge.filt3r.core.filter.FilterCatalog;
import com.bridge.filt3r.core.nodes.NodeInfo;
import com.bridge.filt3r.core.nodes.NodeHistory;
import com.bridge.filt3r.core.nodes.NodeRankFile;
import com.bridge.filt3r.core.nodes.NodeManager;
import com.bridge.filt3r.core.filter.FilterStatus;
import com.bridge.filt3r.core.filter.UserOverrides;
import com.bridge.filt3r.core.firewall.AppRule;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.subscription.ImportSkips;
import com.bridge.filt3r.core.socks.FailureMode;
import com.bridge.filt3r.core.util.ConnectionLog;
import com.bridge.filt3r.core.util.QueryLog;
import com.bridge.filt3r.ui.AppsPanel;
import com.bridge.filt3r.ui.BlurBehind;
import com.bridge.filt3r.ui.Dialogs;
import com.bridge.filt3r.ui.DockedToolbar;
import com.bridge.filt3r.ui.ExemptAppsPanel;
import com.bridge.filt3r.ui.FloatingToolbar;
import com.bridge.filt3r.ui.GlowBackground;
import com.bridge.filt3r.ui.Motion;
import com.bridge.filt3r.ui.LinkImport;
import com.bridge.filt3r.ui.NodesPanel;
import com.bridge.filt3r.ui.QueryLogPanel;
import com.bridge.filt3r.ui.SettingsPanel;
import com.bridge.filt3r.ui.Messages;
import com.bridge.filt3r.ui.Dialogs;
import com.bridge.filt3r.ui.StatusSheets;
import com.bridge.filt3r.ui.StatusView;
import com.bridge.filt3r.ui.SwipeRule;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

public class MainActivity extends Activity
        implements TunnelState.Listener, StatusView.Actions, NodesPanel.Backend, SettingsPanel.Backend,
        QueryLogPanel.Backend, ExemptAppsPanel.Backend, AppsPanel.Backend {

    private static final int REQUEST_VPN = 1;
    private static final int REQUEST_NOTIFICATIONS = 2;
    private static final int REQUEST_EXPORT_LOG = 3;
    private static final int REQUEST_EXPORT_SETTINGS = 4;
    private static final int REQUEST_IMPORT_SETTINGS = 5;
    private static final int REQUEST_FILTER_FILE = 6;
    private static final int REQUEST_IP_FILE = 7;
    private boolean backupSecrets;
    private boolean exportBlocked = true;
    private boolean exportAllowed = true;
    private boolean exportConnections;
    private java.util.function.Consumer<Boolean> exportDone;
    static final String ACTION_CONNECT = "com.bridge.filt3r.action.CONNECT";

    /** What our own notifications, tile and widget send to open the app and connect: carries the install key. */
    static Intent connectIntent(Context ctx) {
        return IntentGuard.attachKey(ctx, new Intent(ACTION_CONNECT)
                .setClass(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    static final String ACTION_DISCONNECT = "com.bridge.filt3r.action.DISCONNECT";
    static final String ACTION_AUTOMATION_CONNECT = "com.bridge.filt3r.action.AUTOMATION_CONNECT";
    static final String ACTION_AUTOMATION_DISCONNECT = "com.bridge.filt3r.action.AUTOMATION_DISCONNECT";
    static final String ACTION_OPEN_NODES = "com.bridge.filt3r.action.OPEN_NODES";
    static final String ACTION_OPEN_LOG = "com.bridge.filt3r.action.OPEN_LOG";
    private static final String KEY_SECTION = "section";
    private static final String KEY_EXPORT_SECRETS = "export_secrets";
    private static final String KEY_EXPORT_BLOCKED = "export_blocked";
    private static final String KEY_EXPORT_ALLOWED = "export_allowed";
    private static final String KEY_EXPORT_CONNECTIONS = "export_connections";
    private static final String KEY_SETTINGS_PAGE = "settings_page";
    private static final int SECTION_COUNT = 5;
    private static final int SLIDE_MS = 300;
    private static final int HANDOVER_MS = 450;
    private static final int MAX_CONTENT_DP = 640;
    private static final long STATS_INTERVAL_MS = 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private StatusView status;
    private FloatingToolbar toolbar;
    private DockedToolbar dock;
    private BlurBehind blurStrip;
    private boolean docked;
    private int section;
    private VelocityTracker velocity;
    private float downX;
    private float downY;
    private boolean swipeAllowed;
    private FrameLayout frame;
    private View panel;
    private Settings settings;
    private UserOverrides overrides;
    private List<FilterCatalog.Entry> filterCatalog; // read from dnsfilter.conf on first use
    private FilterStatus.State lastFilterState = FilterStatus.State.NONE;
    private String lastFilterError = "";
    /** Closes the open panel; during the back gesture the panel shrinks, fades and follows the finger as a preview. */
    private final OnBackAnimationCallback closePanelOnBack = new OnBackAnimationCallback() {
        @Override
        public void onBackProgressed(BackEvent event) {
            if (panel != null && Effects.on(MainActivity.this, Effects.Effect.TRANSITIONS)) {
                float p = event.getProgress();
                float side = event.getSwipeEdge() == BackEvent.EDGE_LEFT ? 1f : -1f;
                float density = getResources().getDisplayMetrics().density;
                panel.setScaleX(1f - 0.15f * p);
                panel.setScaleY(1f - 0.15f * p);
                panel.setAlpha(1f - 0.5f * p);
                panel.setTranslationX(side * 32 * density * p);
            }
        }

        @Override
        public void onBackCancelled() {
            if (panel == null) {
                return;
            }
            if (Effects.on(MainActivity.this, Effects.Effect.TRANSITIONS)) {
                panel.animate().scaleX(1f).scaleY(1f).alpha(1f).translationX(0f).setDuration(150).start();
            } else {
                panel.setScaleX(1f);
                panel.setScaleY(1f);
                panel.setAlpha(1f);
                panel.setTranslationX(0f);
            }
        }

        @Override
        public void onBackInvoked() {
            if (panel instanceof NodesPanel && ((NodesPanel) panel).handleBack()) {
                onBackCancelled(); // the node details closed; the panel stays open
                return;
            }
            if (panel instanceof SettingsPanel && ((SettingsPanel) panel).handleBack()) {
                onBackCancelled(); // undo the shrink preview: the panel stays open
                return; // went back from the block-lists page to the main Settings page
            }
            if (panel instanceof AppsPanel) {
                onBackCancelled(); // undo the shrink preview: Back goes up to Settings, like the screen's own back button
                showSettings();
                return;
            }
            closePanelAnimated();
        }
    };

    private final Runnable statsTick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, STATS_INTERVAL_MS);
        }
    };

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (docked) {
            trackSwipe(ev);
        } else {
            toolbar.poke();
        }
        if (blurStrip != null) {
            blurStrip.pulse();
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        // Keep the system splash until the shield animation has finished, then hand it over to the Status screen.
        getSplashScreen().setOnExitAnimationListener(splash -> {
            long wait = 0;
            if (splash.getIconAnimationStart() != null && splash.getIconAnimationDuration() != null) {
                wait = splash.getIconAnimationStart().plus(splash.getIconAnimationDuration()).toEpochMilli()
                        - System.currentTimeMillis();
            }
            wait = Math.max(0, Math.min(1000, wait));
            if (Effects.ms(this, Effects.Effect.TRANSITIONS, 1) == 0) {
                splash.remove();
                return;
            }
            if (!handOverSplash(splash, wait)) {
                splash.animate().setStartDelay(wait).alpha(0f).setDuration(300)
                        .withEndAction(splash::remove).start();
            }
        });
        settings = new Settings(this);
        overrides = new UserOverrides(new File(getFilesDir(), "filter/additionalHosts.txt"));
        Appearance.apply(this, settings);
        frame = new FrameLayout(this);
        glow = new GlowBackground(this);
        frame.addView(glow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        status = new StatusView(this, this);
        frame.addView(status, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        docked = Settings.TOOLBAR_DOCKED.equals(settings.toolbarStyle());
        View root = frame;
        if (docked) {
            dock = new DockedToolbar(this, this::selectSection);
            dock.addItem(R.drawable.ic_status, getString(R.string.main_section_status));
            dock.addItem(R.drawable.ic_nodes, getString(R.string.main_section_nodes));
            dock.addItem(R.drawable.ic_apps, getString(R.string.main_section_exempt_apps));
            dock.addItem(R.drawable.ic_log, getString(R.string.main_section_query_log));
            dock.addItem(R.drawable.ic_settings, getString(R.string.main_section_settings));
            dock.select(0);
            // The screen and its panels sit in frame; the blur strip and the dock sit above it, so the
            // strip can copy the frame without drawing itself.
            FrameLayout outer = new FrameLayout(this);
            outer.addView(frame, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            if (Effects.on(this, Effects.Effect.BLUR)) {
                blurStrip = new BlurBehind(this, frame);
                outer.addView(blurStrip, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, (int) (112 * getResources().getDisplayMetrics().density),
                        Gravity.BOTTOM));
            }
            FrameLayout.LayoutParams dockParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            dockParams.bottomMargin = (int) (8 * getResources().getDisplayMetrics().density);
            outer.addView(dock, dockParams);
            root = outer;
        } else {
            toolbar = new FloatingToolbar(this);
            frame.addView(toolbar, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM));
            toolbar.addItem(R.drawable.ic_nodes, getString(R.string.main_section_nodes),
                    () -> openPanel(() -> new NodesPanel(this, this, this::closePanelAnimated)));
            toolbar.addItem(R.drawable.ic_apps, getString(R.string.main_section_exempt_apps),
                    () -> openPanel(() -> new ExemptAppsPanel(this, this, this::closePanelAnimated)));
            toolbar.addItem(R.drawable.ic_log, getString(R.string.main_section_query_log),
                    () -> openPanel(() -> new QueryLogPanel(this, this, this::closePanelAnimated)));
            toolbar.addItem(R.drawable.ic_settings, getString(R.string.main_section_settings),
                    () -> openPanel(() -> new SettingsPanel(this, this, this::closePanelAnimated)));
            toolbar.setAutoHide(!settings.toolbarPinned());
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            applyInsets(v, insets);
            // With the keyboard up the toolbar would sit on top of it and cover what is being typed.
            if (dock != null) {
                dock.setVisibility(insets.isVisible(WindowInsets.Type.ime()) ? View.GONE : View.VISIBLE);
                if (blurStrip != null) {
                    blurStrip.setVisibility(dock.getVisibility());
                }
            }
            return WindowInsets.CONSUMED;
        });
        final View screen = root;
        // The content follows the keyboard while it slides in or out, instead of jumping at the end.
        root.setWindowInsetsAnimationCallback(new WindowInsetsAnimation.Callback(
                WindowInsetsAnimation.Callback.DISPATCH_MODE_STOP) {
            @Override
            public WindowInsets onProgress(WindowInsets insets, List<WindowInsetsAnimation> running) {
                applyInsets(screen, insets);
                return insets;
            }
        });
        setContentView(root);
        if (savedInstanceState != null) {
            // The file picker is another activity: this one may be rebuilt while it is open, and the answer
            // must still write what the user chose.
            backupSecrets = savedInstanceState.getBoolean(KEY_EXPORT_SECRETS, backupSecrets);
            exportBlocked = savedInstanceState.getBoolean(KEY_EXPORT_BLOCKED, exportBlocked);
            exportAllowed = savedInstanceState.getBoolean(KEY_EXPORT_ALLOWED, exportAllowed);
            exportConnections = savedInstanceState.getBoolean(KEY_EXPORT_CONNECTIONS, exportConnections);
            if (docked) {
                showSection(savedInstanceState.getInt(KEY_SECTION), 0);
            } else if (savedInstanceState.getInt(KEY_SECTION) > 0) {
                int index = savedInstanceState.getInt(KEY_SECTION);
                openPanel(() -> sectionPanel(index));
            }
            if (panel instanceof SettingsPanel) {
                ((SettingsPanel) panel).openPage(savedInstanceState.getInt(KEY_SETTINGS_PAGE));
            }
        }

        // Ask on a fresh launch only, and only while the permission is missing (not again after every rotation).
        if (savedInstanceState == null
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        }
        if (savedInstanceState == null) {
            handleIntent(getIntent());
        }
        try {
            Shortcuts.publish(this);
        } catch (RuntimeException e) {
            // Launcher shortcuts are a convenience: never fail startup over them.
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Runs a quick-settings tile or launcher shortcut action, once. */
    private void handleIntent(Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (action == null || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            return; // nothing to do, or the app was reopened from Recents: do not repeat an old action
        }
        setIntent(new Intent()); // so a rotation does not repeat the action
        if (Intent.ACTION_SEND.equals(action)) {
            // Any app may share text to us, so this only ever shows a confirm dialog.
            openSection(1); // an open Settings page would keep its old fields and could overwrite the import
            LinkImport.fromText(this, frame, intent.getCharSequenceExtra(Intent.EXTRA_TEXT), this, this,
                    () -> {
                        if (panel instanceof NodesPanel) {
                            ((NodesPanel) panel).reload();
                        }
                    });
            return;
        }
        if (ACTION_AUTOMATION_CONNECT.equals(action) || ACTION_AUTOMATION_DISCONNECT.equals(action)) {
            // Both gates must pass: the Settings switch, and the automation key that only the user can read in Settings.
            if (!settings.allowAutomation() || !IntentGuard.hasAutomationKey(this, intent)) {
                return;
            }
            if (ACTION_AUTOMATION_CONNECT.equals(action)) {
                connect();
            } else {
                disconnect();
            }
            return;
        }
        if ((ACTION_CONNECT.equals(action) || ACTION_DISCONNECT.equals(action))
                && !IntentGuard.hasKey(this, intent)) {
            return; // another app sent this: only our tile, widget and shortcuts may connect or disconnect
        }
        if (ACTION_CONNECT.equals(action)) {
            connect();
        } else if (ACTION_DISCONNECT.equals(action)) {
            disconnect();
        } else if (ACTION_OPEN_NODES.equals(action)) {
            openSection(1);
        } else if (ACTION_OPEN_LOG.equals(action)) {
            openSection(3);
        } else if (android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES.equals(action)) {
            status.showPauseChoices(); // the tile was long-pressed
        }
    }

    /** Opens a panel by section number in either toolbar style. */
    private void openSection(int index) {
        if (docked) {
            if (index != section) {
                showSection(index, Integer.signum(index - section));
            }
        } else {
            closePanel();
            openPanel(() -> sectionPanel(index));
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(KEY_EXPORT_SECRETS, backupSecrets);
        outState.putBoolean(KEY_EXPORT_BLOCKED, exportBlocked);
        outState.putBoolean(KEY_EXPORT_ALLOWED, exportAllowed);
        outState.putBoolean(KEY_EXPORT_CONNECTIONS, exportConnections);
        if (docked) {
            outState.putInt(KEY_SECTION, section);
        } else {
            outState.putInt(KEY_SECTION, panel instanceof NodesPanel ? 1
                    : panel instanceof ExemptAppsPanel ? 2
                    : panel instanceof QueryLogPanel ? 3
                    : panel instanceof SettingsPanel || panel instanceof AppsPanel ? 4 : 0);
        }
        outState.putInt(KEY_SETTINGS_PAGE, panel instanceof SettingsPanel ? ((SettingsPanel) panel).page() : 0);
    }

    @Override
    protected void onStart() {
        super.onStart();
        TunnelState.register(this);
        onTunnelState(TunnelState.get());
        updateGlow();
        handler.post(statsTick);
    }

    @Override
    protected void onStop() {
        handler.removeCallbacks(statsTick);
        glow.setRunning(false); // onStart starts it again if it should run
        if (toolbar != null) toolbar.pause();
        TunnelState.unregister(this);
        super.onStop();
    }

    /** Pads the screen by the system bars and, while the keyboard is up, by the keyboard. */
    private void applyInsets(View v, WindowInsets insets) {
        Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        Insets ime = insets.getInsets(WindowInsets.Type.ime());
        // On wide screens (tablet, landscape fold) keep the content in a centred column.
        float density = getResources().getDisplayMetrics().density;
        int extra = (int) (Math.max(0, getResources().getConfiguration().screenWidthDp - MAX_CONTENT_DP)
                / 2f * density);
        v.setPadding(bars.left + extra, bars.top, bars.right + extra, Math.max(bars.bottom, ime.bottom));
    }

    /**
     * Lets the splash icon travel to the Status shield while the splash background fades away.
     * Returns false (and does nothing) when the Status screen is not what is showing.
     */
    private boolean handOverSplash(android.window.SplashScreenView splash, long wait) {
        View icon = splash.getIconView();
        android.graphics.drawable.Drawable background = splash.getBackground();
        int[] shieldAt = new int[2];
        if (icon == null || background == null || icon.getWidth() == 0 || panel != null || section != 0
                || !status.heroShieldCenter(shieldAt) || status.heroShieldSize() == 0) {
            return false;
        }
        int[] iconAt = new int[2];
        icon.getLocationOnScreen(iconAt);
        float dx = shieldAt[0] - (iconAt[0] + icon.getWidth() / 2f);
        float dy = shieldAt[1] - (iconAt[1] + icon.getHeight() / 2f);
        // The splash icon fills about two thirds of its view; the Status shield is a picture of heroShieldSize.
        float scale = status.heroShieldSize() / (icon.getWidth() * 2f / 3f);
        background.mutate();
        android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofInt(255, 0);
        fade.setStartDelay(wait);
        fade.setDuration(HANDOVER_MS);
        fade.addUpdateListener(a -> background.setAlpha((int) a.getAnimatedValue()));
        fade.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                splash.remove();
            }
        });
        icon.animate().setStartDelay(wait).setDuration(HANDOVER_MS)
                .translationX(dx).translationY(dy).scaleX(scale).scaleY(scale).alpha(0f)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        fade.start();
        return true;
    }

    @Override
    public void onTunnelState(TunnelState.State state) {
        status.setState(StatusView.State.valueOf(state.name()));
        status.setPausedUntil(TunnelState.pausedUntil());
        showRestartDot(); // TunnelState cleared the flag itself when the tunnel stopped or restarted
        if (state == TunnelState.State.FAILED && Filt3rVpnService.takeResolverFailure()) {
            Messages.show(frame, getString(R.string.main_resolver_unreachable), getString(R.string.main_retry), this::connect);
        }
    }

    private void refresh() {
        String notice = Filt3rVpnService.takeNotice();
        if (notice != null) {
            Messages.show(frame, notice);
        }
        FilterStatus.Snapshot filter = FilterStatus.get();
        if (lastFilterState == FilterStatus.State.DOWNLOADING && filter.state != lastFilterState) {
            if (filter.state == FilterStatus.State.OK) {
                long names = filter.unique >= 0 ? filter.unique : filter.entries;
                String updated = getString(R.string.main_filter_updated, names);
                if (filter.failedLists > 0) {
                    updated += getResources().getQuantityString(R.plurals.main_filter_updated_lists_failed,
                            filter.failedLists, filter.failedLists, filter.error);
                }
                Messages.show(frame, updated);
            } else if (filter.state == FilterStatus.State.FAILED && !filter.error.equals(lastFilterError)) {
                lastFilterError = filter.error;
                Messages.show(frame, getString(R.string.main_filter_update_failed, filter.error));
            }
        }
        lastFilterState = filter.state;
        if (dock != null) {
            int working = 0;
            if (TunnelState.get() == TunnelState.State.RUNNING) {
                for (NodeInfo n : Filt3rVpnService.nodeStatus()) {
                    if (n.state == NodeInfo.State.WORKING) {
                        working++;
                    }
                }
            }
            dock.setBadge(1, working, getString(R.string.main_badge_working));
        }
        if (TunnelState.get() != TunnelState.State.RUNNING) {
            return;
        }
        status.update(snapshot());
    }

    /** Everything the Status screen and the traffic window show, read from the service now. */
    private StatusView.Snapshot snapshot() {
        StatusView.Snapshot s = new StatusView.Snapshot();
        NodeInfo node = Filt3rVpnService.currentNode();
        if (node != null) {
            s.nodeName = node.node.name;
            s.nodeMs = node.medianMs;
            s.nodeIpv6 = node.ipv6;
            s.nodeIp = node.node.host;
            if (settings.historyEnabled()) {
                NodeHistory history = NodeHistories.get(this);
                NodeHistory.Stats stats = history.stats(NodeManager.keyOf(node.node));
                s.nodeConnections = stats.connections;
                s.nodeTotalMs = stats.totalMs;
                s.nodeFailovers = history.summary().failovers;
            }
        }
        s.trafficBytes = Filt3rVpnService.trafficBytes();
        s.dnsCounts = Filt3rVpnService.dnsCounts();
        TrafficHistory.Snap graph = TrafficHistory.snapshot();
        s.graphDown = graph.down;
        s.graphUp = graph.up;
        s.peakBps = graph.peakBps;
        s.sessionStartMs = graph.startMs;
        String[] resolver = Filt3rVpnService.resolver();
        if (resolver != null) {
            s.resolverName = resolver[0];
            s.resolverIp = resolver[1];
        }
        s.filterText = FilterStatusText.describe(this, FilterStatus.get(), true, System.currentTimeMillis());
        return s;
    }

    @Override
    public void openNodeLookup() {
        NodeInfo node = Filt3rVpnService.currentNode();
        if (node == null || TunnelState.get() != TunnelState.State.RUNNING) {
            Messages.show(frame, getString(R.string.lookup_connect_first), Snackbar.LENGTH_SHORT);
            return;
        }
        StatusSheets.showLookup(this, node.node.host, Filt3rVpnService::lookupIp, () -> openSection(1));
    }

    @Override
    public void openTrafficDetails() {
        if (TunnelState.get() != TunnelState.State.RUNNING) {
            Messages.show(frame, getString(R.string.traffic_not_running), Snackbar.LENGTH_SHORT);
            return;
        }
        StatusSheets.showTraffic(this, this::snapshot);
    }

    @Override
    public void resetCounters() {
        if (TunnelState.get() != TunnelState.State.RUNNING) {
            return;
        }
        Dialogs.confirm(this, getString(R.string.traffic_reset_title), getString(R.string.traffic_reset_message),
                getString(R.string.traffic_reset_action), () -> {
                    Filt3rVpnService.resetCounters();
                    Effects.haptic(frame, HapticFeedbackConstants.CONFIRM);
                    Messages.show(frame, getString(R.string.traffic_reset_done), Snackbar.LENGTH_SHORT);
                });
    }

    @Override
    public void openDnsSettings() {
        openSection(4);
        if (panel instanceof SettingsPanel) {
            ((SettingsPanel) panel).openPage(SettingsPanel.PAGE_DNS);
        }
    }

    @Override
    public void openDnsDetails() {
        StatusSheets.showDns(this, settings.queryLogEnabled(), QueryLogs.get(this).lines(), () -> {
            settings.setQueryLogEnabled(true);
            Messages.show(frame, getString(R.string.dns_sheet_log_on), Snackbar.LENGTH_SHORT);
        }, this::openBlockedLog);
    }

    private void openBlockedLog() {
        openSection(3);
        if (panel instanceof QueryLogPanel) {
            ((QueryLogPanel) panel).showBlockedOnly();
        }
    }

    @Override
    public void openApps() {
        swapPanel(() -> new AppsPanel(this, this, this::showSettings));
    }

    private void showSettings() {
        swapPanel(() -> new SettingsPanel(this, this, this::closePanelAnimated));
    }

    @Override
    public void showAppConnections(Set<String> keys, String label) {
        openSection(3);
        if (panel instanceof QueryLogPanel) {
            ((QueryLogPanel) panel).showApp(keys, label);
        }
    }

    @Override
    public void showConnectionLog() {
        openSection(3);
        if (panel instanceof QueryLogPanel) {
            ((QueryLogPanel) panel).showConnections();
        }
    }

    /** Puts another panel in place of the open one at once, without a slide; Back still closes it the same way. */
    private void swapPanel(Supplier<View> factory) {
        View old = panel;
        if (old == null) {
            return;
        }
        panel = factory.get();
        frame.addView(panel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        frame.removeView(old);
    }

    @Override
    public void connect() {
        Intent consent = VpnService.prepare(this);
        if (consent != null) {
            startActivityForResult(consent, REQUEST_VPN);
        } else {
            startVpn();
        }
    }

    @Override
    public void disconnect() {
        startService(new Intent(this, Filt3rVpnService.class).setAction(Filt3rVpnService.ACTION_STOP));
    }

    @Override
    public void restart() {
        startForegroundService(new Intent(this, Filt3rVpnService.class)
                .setAction(Filt3rVpnService.ACTION_RESTART));
        closePanelAnimated(); // back to Status, where the reconnect shows
    }

    @Override
    public void pause(int minutes) {
        startService(new Intent(this, Filt3rVpnService.class)
                .setAction(Filt3rVpnService.ACTION_PAUSE)
                .putExtra(Filt3rVpnService.EXTRA_MINUTES, minutes));
    }

    @Override
    public void resume() {
        startService(new Intent(this, Filt3rVpnService.class).setAction(Filt3rVpnService.ACTION_RESUME));
    }

    @Override
    public boolean restartPending() {
        return TunnelState.restartPending();
    }

    @Override
    public void setRestartPending(boolean pending) {
        TunnelState.setRestartPending(pending);
        showRestartDot();
    }

    private void showRestartDot() {
        if (dock != null) {
            dock.setDot(4, TunnelState.restartPending(), getString(R.string.main_dot_restart_waiting));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_VPN && resultCode == RESULT_OK) {
            startVpn();
        } else if (requestCode == REQUEST_EXPORT_LOG) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                writeQueryLog(data.getData());
            } else {
                finishExport(false); // the picker was cancelled
            }
        } else if (requestCode == REQUEST_EXPORT_SETTINGS && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            writeSettingsBackup(data.getData());
        } else if (requestCode == REQUEST_IMPORT_SETTINGS && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            readSettingsBackup(data.getData());
        } else if (requestCode == REQUEST_FILTER_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            copyListFile(LocalLists.HOSTS, data.getData());
        } else if (requestCode == REQUEST_IP_FILE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            copyListFile(LocalLists.IPS, data.getData());
        }
    }

    @Override
    public void pickListFile(boolean ip) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(pick, ip ? REQUEST_IP_FILE : REQUEST_FILTER_FILE);
    }

    /** Copies the picked list into the app, off the main thread (a big file on slow storage). */
    private void copyListFile(String kind, Uri uri) {
        Thread t = new Thread(() -> {
            String error = null;
            try {
                LocalLists.importFile(this, kind, uri);
            } catch (LocalLists.ImportException e) {
                error = e.getMessage(); // written for the user
            } catch (IOException | RuntimeException e) {
                error = getString(R.string.local_list_read_failed); // the raw message can hold an app path
            }
            String shown = error;
            runOnUiThread(() -> {
                if (shown != null) {
                    Messages.show(frame, shown);
                } else if (panel instanceof SettingsPanel) {
                    ((SettingsPanel) panel).localListsChanged();
                }
            });
        }, "import-list");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public List<String> localLists(boolean ip) {
        return LocalLists.names(this, ip ? LocalLists.IPS : LocalLists.HOSTS);
    }

    @Override
    public void removeLocalList(boolean ip, String name) {
        LocalLists.remove(this, ip ? LocalLists.IPS : LocalLists.HOSTS, name);
    }

    /** Tells the query log screen how the export ended, so its icon can show the result. */
    private void finishExport(boolean ok) {
        java.util.function.Consumer<Boolean> done = exportDone;
        exportDone = null;
        if (done != null) {
            done.accept(ok);
        }
    }

    @Override
    public void exportSettings(boolean includeSecrets) {
        backupSecrets = includeSecrets;
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "filt3r-settings-" + stamp + ".json");
        startActivityForResult(pick, REQUEST_EXPORT_SETTINGS);
    }

    /** Writes the backup to the picked file, off the main thread (the target may be slow). */
    private void writeSettingsBackup(Uri uri) {
        boolean secrets = backupSecrets;
        Thread t = new Thread(() -> {
            String result;
            try {
                byte[] bytes = SettingsBackup.export(settings, overrides, getFilesDir(), secrets, version())
                        .getBytes(StandardCharsets.UTF_8);
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    out.write(bytes);
                }
                result = getString(R.string.main_backup_saved);
            } catch (IOException | RuntimeException e) {
                result = getString(R.string.main_backup_save_failed);
            }
            String shown = result;
            runOnUiThread(() -> Messages.show(frame, shown));
        }, "export-settings");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void importSettings() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(pick, REQUEST_IMPORT_SETTINGS);
    }

    /** Reads and checks the picked file off the main thread; nothing changes until the user confirms. */
    private void readSettingsBackup(Uri uri) {
        Thread t = new Thread(() -> {
            BackupFormat.Backup backup = null;
            String error = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] bytes = in.readNBytes(BackupFormat.MAX_BYTES + 1);
                backup = BackupFormat.parse(new String(bytes, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                error = "file".equals(e.getMessage()) ? getString(R.string.main_backup_not_backup)
                        : getString(R.string.main_backup_bad_value, e.getMessage());
            } catch (IOException | RuntimeException e) {
                error = getString(R.string.main_backup_read_failed);
            }
            BackupFormat.Backup checked = backup;
            String shownError = error;
            String details = checked == null ? "" : restoreDetails(checked); // app labels: not on the main thread
            runOnUiThread(() -> {
                if (shownError != null) {
                    Messages.show(frame, shownError);
                } else {
                    confirmRestore(checked, details);
                }
            });
        }, "import-settings");
        t.setDaemon(true);
        t.start();
    }

    private void confirmRestore(BackupFormat.Backup backup, String details) {
        String extras = (backup.hasSecrets() ? getString(R.string.main_backup_confirm_secrets,
                backup.subscriptions.size(), backup.manualNodes.size()) : "")
                + (backup.appRules != null ? getString(R.string.main_backup_confirm_app_rules, backup.appRules.size()) : "")
                + (backup.answers.isEmpty() ? "" : getString(R.string.main_backup_confirm_answers, backup.answers.size()))
                + details;
        String message = backup.exemptApps != null
                ? getString(R.string.main_backup_confirm_message, backup.settings.size(),
                        backup.exemptApps.size(), backup.rules.size(), extras)
                : getString(R.string.main_backup_confirm_no_apps, backup.settings.size(),
                        backup.rules.size(), extras);
        Dialogs.confirm(this, getString(R.string.main_backup_confirm_title), message,
                getString(R.string.main_backup_confirm_action), () -> applyBackup(backup));
    }

    /** What the file changes that matters for safety, in plain words; each part starts with a blank line. Nothing is cut: a long list scrolls. */
    private String restoreDetails(BackupFormat.Backup backup) {
        Set<String> onNow = new HashSet<>();
        if (settings.ipBlockEnabled()) {
            onNow.add(BackupChanges.IP_BLOCK);
        }
        if (settings.fragmentHello()) {
            onNow.add(BackupChanges.FRAGMENT_HELLO);
        }
        Set<String> lists = settings.enabledFilterLists();
        if (lists == null || !lists.isEmpty()) { // null: the defaults in dnsfilter.conf are on
            onNow.add(BackupChanges.ENABLED_LISTS);
        }
        BackupChanges c = BackupChanges.of(backup, onNow);
        StringBuilder out = new StringBuilder();
        if (c.setsFailureMode) {
            out.append(getString(c.failsOpen ? R.string.main_backup_detail_fail_open
                    : R.string.main_backup_detail_fail_closed));
        }
        if (c.resolverStamp != null) {
            boolean checked = c.resolverStamp.equals(Settings.DEFAULT_RESOLVER_STAMP);
            for (ResolverStore.Info r : new ResolverStore(getFilesDir()).load()) {
                checked |= c.resolverStamp.equals(r.stamp);
            }
            // The name is the file's own text: clean it like an app label before it reaches a safety dialog.
            out.append(getString(checked ? R.string.main_backup_detail_resolver_listed
                    : R.string.main_backup_detail_resolver_unlisted,
                    AppId.cleanLabel(c.resolverName, "?"), c.resolverHost != null ? c.resolverHost : "?"));
        }
        if (!c.answers.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            for (BackupFormat.Answer a : c.answers) {
                pairs.add(getString(R.string.main_backup_detail_answer, a.host, a.ip));
            }
            out.append(getString(R.string.main_backup_detail_answers, String.join(", ", pairs)));
        }
        if (c.exemptApps != null && !c.exemptApps.isEmpty()) {
            PackageManager pm = getPackageManager();
            List<String> names = new ArrayList<>();
            for (String pkg : c.exemptApps) {
                try {
                    String label = AppId.cleanLabel(
                            String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))), pkg);
                    names.add(getString(R.string.main_backup_detail_app, label, pkg));
                } catch (PackageManager.NameNotFoundException e) {
                    names.add(pkg); // not installed here
                }
            }
            out.append(getString(R.string.main_backup_detail_exempt, String.join(", ", names)));
        }
        if (!c.filterHosts.isEmpty()) {
            out.append(getString(R.string.main_backup_detail_filter_hosts, String.join(", ", c.filterHosts)));
        }
        if (!c.turnedOff.isEmpty()) {
            List<String> off = new ArrayList<>();
            for (String key : c.turnedOff) {
                off.add(getString(BackupChanges.IP_BLOCK.equals(key) ? R.string.main_backup_off_ip_block
                        : BackupChanges.FRAGMENT_HELLO.equals(key) ? R.string.main_backup_off_fragment
                        : R.string.main_backup_off_lists));
            }
            out.append(getString(R.string.main_backup_detail_off, String.join(", ", off)));
        }
        return out.toString();
    }

    /** Applies the confirmed backup off the main thread (every rule rewrites the rules file). */
    private void applyBackup(BackupFormat.Backup backup) {
        Thread t = new Thread(() -> {
            SettingsBackup.Result result = null;
            try {
                result = SettingsBackup.apply(backup, settings, overrides, getFilesDir());
            } catch (IOException | RuntimeException e) {
                // reported below
            }
            SettingsBackup.Result done = result;
            runOnUiThread(() -> {
                if (done == null) {
                    Messages.show(frame, getString(R.string.main_backup_read_failed));
                    return;
                }
                boolean on = running();
                com.google.android.material.dialog.MaterialAlertDialogBuilder b = Dialogs.builder(this)
                        .setTitle(R.string.main_backup_done_title)
                        .setMessage(getString(R.string.main_backup_done_message, done.rulesApplied, done.rulesSkipped)
                                + (done.appRulesSkipped > 0
                                        ? getString(R.string.main_backup_done_app_rules_skipped, done.appRulesSkipped) : "")
                                + (done.subscriptions + done.nodes > 0
                                        ? getString(R.string.main_backup_done_secrets, done.subscriptions, done.nodes) : "")
                                + (done.nodesSkipped > 0
                                        ? getString(R.string.main_backup_done_nodes_skipped, done.nodesSkipped) : ""));
                if (on) {
                    b.setPositiveButton(R.string.main_backup_restart_now, (d, w) -> restart())
                            .setNegativeButton(R.string.main_backup_later, null);
                } else {
                    b.setPositiveButton(android.R.string.ok, null);
                }
                // The look may have changed: rebuild the screen once the dialog is gone.
                b.setOnDismissListener(d -> recreate());
                b.show();
            });
        }, "apply-backup");
        t.setDaemon(true);
        t.start();
    }

    /** The kept lines of the chosen side (DNS or connections) and kinds, oldest first. */
    private List<String> exportLines(boolean connections, boolean blocked, boolean allowed) {
        List<String> out = new ArrayList<>();
        if (connections) {
            for (String line : connectionLines()) {
                ConnectionLog.Entry e = ConnectionLog.parse(line);
                if (e != null && (e.blocked ? blocked : allowed)) {
                    out.add(line);
                }
            }
            return out;
        }
        for (String line : queryLines()) {
            QueryLog.Entry e = QueryLog.parse(line);
            if (e != null && (e.blocked ? blocked : allowed)) {
                out.add(line);
            }
        }
        return out;
    }

    /** Saves the chosen query lines to the file the user picked. Runs off the main thread: the target may be slow. */
    private void writeQueryLog(Uri uri) {
        List<String> lines = exportLines(exportConnections, exportBlocked, exportAllowed);
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            text.append(line).append('\n');
        }
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        int count = lines.size();
        Thread t = new Thread(() -> {
            String result;
            boolean ok;
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                out.write(bytes);
                result = getResources().getQuantityString(R.plurals.main_export_saved, count, count);
                ok = true;
            } catch (IOException | RuntimeException e) {
                result = getString(R.string.main_export_save_failed);
                ok = false;
            }
            String shown = result;
            boolean saved = ok;
            runOnUiThread(() -> {
                Messages.show(frame, shown);
                finishExport(saved);
            });
        }, "export-log");
        t.setDaemon(true);
        t.start();
    }

    private void startVpn() {
        startForegroundService(new Intent(this, Filt3rVpnService.class));
    }

    private void openPanel(Supplier<View> factory) {
        if (panel != null) {
            return;
        }
        panel = factory.get();
        frame.addView(panel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, closePanelOnBack);
        enterPanel(panel, 0);
        updateGlow();
    }

    private void closePanel() {
        if (panel == null) {
            return;
        }
        frame.removeView(panel);
        panel = null;
        updateGlow();
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(closePanelOnBack);
        if (docked) {
            section = 0;
            dock.select(0);
        }
    }

    private GlowBackground glow;

    /** The animated background runs only on the Status screen, and only with the Animated background effect. */
    private void updateGlow() {
        glow.setRunning(panel == null && Effects.on(this, Effects.Effect.SHADER));
    }

    private void selectSection(int index) {
        if (index != section) {
            Effects.haptic(dock, HapticFeedbackConstants.SEGMENT_TICK);
            showSection(index, Integer.signum(index - section));
        }
    }

    /**
     * Shows section {@code index} (0 = status, no panel). {@code dir} is +1, -1 or 0 for no slide.
     * The panel being left stays under the new one until the transition ends, so the Status screen
     * never shows through between two panels.
     */
    private void showSection(int index, int dir) {
        View old = panel;
        panel = null;
        if (old != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(closePanelOnBack);
        }
        section = index;
        dock.select(index);
        if (index == 0) {
            retirePanel(old, true);
            updateGlow();
            return;
        }
        panel = sectionPanel(index);
        if (blurStrip != null) {
            blurStrip.pulse();
        }
        frame.addView(panel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, closePanelOnBack);
        enterPanel(panel, dir);
        retirePanel(old, false);
        updateGlow();
    }

    /** Removes a panel that is no longer current: at once, or after the new panel has come in (or a fade-out). */
    private void retirePanel(View old, boolean fadeOut) {
        if (old == null) {
            return;
        }
        int ms = Effects.ms(this, Effects.Effect.TRANSITIONS, SLIDE_MS);
        if (ms == 0) {
            frame.removeView(old);
        } else if (fadeOut) {
            leavePanel(old);
        } else {
            old.postDelayed(() -> frame.removeView(old), ms + 50);
        }
    }

    /** Brings a panel in with the chosen transition style (slide, fade or pop), if effects allow. */
    private void enterPanel(View p, int dir) {
        int ms = Effects.ms(this, Effects.Effect.TRANSITIONS, SLIDE_MS);
        if (ms == 0) {
            return;
        }
        int style = Effects.transitionStyle(this);
        if (style == Effects.STYLE_SLIDE && dir != 0) {
            p.setTranslationX(dir * frame.getWidth());
            if (Motion.spring(p, DynamicAnimation.TRANSLATION_X, dir * frame.getWidth(), 0f, false, null) == null) {
                p.animate().translationX(0).setDuration(ms).start();
            }
        } else if (style == Effects.STYLE_SLIDE) { // no direction (floating toolbar): rise from the bottom
            p.setTranslationY(frame.getHeight() * 0.25f);
            p.setAlpha(0f);
            p.animate().alpha(1f).setDuration(ms).start();
            if (Motion.spring(p, DynamicAnimation.TRANSLATION_Y, frame.getHeight() * 0.25f, 0f, false, null) == null) {
                p.animate().translationY(0).setDuration(ms).start();
            }
        } else if (style == Effects.STYLE_POP) {
            p.setAlpha(0f);
            p.setScaleX(0.8f);
            p.setScaleY(0.8f);
            p.animate().alpha(1f).setDuration(ms).start();
            if (Motion.spring(p, DynamicAnimation.SCALE_X, 0.8f, 1f, true, null) != null) {
                Motion.spring(p, DynamicAnimation.SCALE_Y, 0.8f, 1f, true, null);
            } else {
                p.animate().scaleX(1f).scaleY(1f).setInterpolator(new android.view.animation.OvershootInterpolator())
                        .setDuration(ms).start();
            }
        } else {
            p.setAlpha(0f);
            p.animate().alpha(1f).setDuration(ms).start();
        }
    }

    /** Closes the open panel with the chosen style (the back button, the back gesture, or a panel's own back). */
    private void closePanelAnimated() {
        View old = panel;
        if (old == null) {
            return;
        }
        panel = null;
        getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(closePanelOnBack);
        if (docked) {
            section = 0;
            dock.select(0);
        }
        leavePanel(old);
        updateGlow();
    }

    /** Takes a panel out of the window with the chosen style, then removes it. */
    private void leavePanel(View old) {
        int ms = Effects.ms(this, Effects.Effect.TRANSITIONS, SLIDE_MS);
        if (ms == 0) {
            frame.removeView(old);
            return;
        }
        int style = Effects.transitionStyle(this);
        android.view.ViewPropertyAnimator a = old.animate().setDuration(ms);
        if (style == Effects.STYLE_POP) {
            // shrinks away while fading
            a.alpha(0f).scaleX(0.7f).scaleY(0.7f)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator());
        } else if (style == Effects.STYLE_SLIDE) {
            // drops off the bottom of the screen without fading, the mirror of how it rose
            a.translationY(frame.getHeight())
                    .setInterpolator(new android.view.animation.AccelerateInterpolator());
        } else {
            a.alpha(0f);
        }
        a.withEndAction(() -> frame.removeView(old)).start();
    }

    private View sectionPanel(int index) {
        switch (index) {
            case 1:
                return new NodesPanel(this, this, this::closePanelAnimated);
            case 2:
                return new ExemptAppsPanel(this, this, this::closePanelAnimated);
            case 3:
                return new QueryLogPanel(this, this, this::closePanelAnimated);
            default:
                return new SettingsPanel(this, this, this::closePanelAnimated);
        }
    }

    private void changeSection(int target) {
        if (target < 0 || target >= SECTION_COUNT || target == section) {
            return;
        }
        Effects.haptic(frame, HapticFeedbackConstants.SEGMENT_TICK);
        showSection(target, Integer.signum(target - section));
    }

    /** Observes touches for horizontal swipes between sections. Never consumes the event. */
    private void trackSwipe(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                // Not on a Settings sub-page: there the gesture belongs to the page, and Back goes up.
                swipeAllowed = !(getCurrentFocus() instanceof EditText)
                        && !(panel instanceof SettingsPanel
                        && ((SettingsPanel) panel).page() != SettingsPanel.PAGE_HOME);
                if (velocity == null) {
                    velocity = VelocityTracker.obtain();
                } else {
                    velocity.clear();
                }
                velocity.addMovement(ev);
                break;
            case MotionEvent.ACTION_MOVE:
                if (velocity != null) {
                    velocity.addMovement(ev);
                }
                break;
            case MotionEvent.ACTION_UP:
                if (velocity != null && swipeAllowed) {
                    velocity.addMovement(ev);
                    velocity.computeCurrentVelocity(1000);
                    int dir = SwipeRule.direction(ev.getX() - downX, ev.getY() - downY, velocity.getXVelocity());
                    if (dir != 0) {
                        changeSection(section + dir);
                    }
                }
                releaseVelocity();
                break;
            case MotionEvent.ACTION_CANCEL:
                releaseVelocity();
                break;
            default:
                break;
        }
    }

    private void releaseVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    @Override
    public List<NodeInfo> nodes() {
        return Filt3rVpnService.nodeStatus();
    }

    @Override
    public boolean retest(Runnable done) {
        return Filt3rVpnService.retestNodes(done);
    }

    @Override
    public boolean retestNode(Node node, Runnable done) {
        return Filt3rVpnService.retestNode(node, done);
    }

    @Override
    public boolean updateSubscriptions(java.util.function.Consumer<Boolean> done) {
        return Filt3rVpnService.updateSubscriptionsNow(-1, done);
    }

    @Override
    public boolean pin(Node node, Runnable done) {
        return Filt3rVpnService.pinNode(node, done);
    }

    @Override
    public void unpin() {
        Filt3rVpnService.unpinNode();
    }

    @Override
    public boolean sortBySpeed() {
        return settings.nodeSortBySpeed();
    }

    @Override
    public void setSortBySpeed(boolean bySpeed) {
        settings.setNodeSortBySpeed(bySpeed);
    }

    @Override
    public java.util.Set<String> hiddenNodes() {
        return settings.hiddenNodes();
    }

    @Override
    public void hideNode(Node node) {
        java.util.Set<String> keys = settings.hiddenNodes();
        keys.add(com.bridge.filt3r.core.nodes.NodeManager.keyOf(node));
        settings.setHiddenNodes(keys);
        if (running()) {
            setRestartPending(true);
        }
    }

    @Override
    public void showHiddenNodes() {
        settings.setHiddenNodes(new java.util.HashSet<>());
        if (running()) {
            setRestartPending(true);
        }
    }

    @Override
    public String lastTestText() {
        long t = Filt3rVpnService.lastNodeTestMs();
        return t <= 0 ? getString(R.string.main_nodes_not_tested)
                : getString(R.string.main_nodes_tested, FilterStatusText.ago(this, t, System.currentTimeMillis()));
    }

    @Override
    public String scanText() {
        NodeManager.ScanStatus s = Filt3rVpnService.scanStatus();
        if (s == null) {
            return "";
        }
        if (s.running) {
            return getString(R.string.main_nodes_scanning, s.done, s.total);
        }
        if (s.doneAgoMs < 0) {
            return getString(R.string.main_nodes_scan_waiting);
        }
        long now = System.currentTimeMillis();
        return getString(R.string.main_nodes_scan_done, FilterStatusText.ago(this, now - s.doneAgoMs, now),
                s.fast, NodeManager.FAST_MS);
    }

    @Override
    public String agoText(long agoMs) {
        long now = System.currentTimeMillis();
        return FilterStatusText.ago(this, now - agoMs, now);
    }

    // ---- SettingsPanel.Backend ----

    @Override
    public boolean running() {
        TunnelState.State s = TunnelState.get();
        return s == TunnelState.State.RUNNING || s == TunnelState.State.STARTING;
    }

    @Override
    public int subscriptionSlots() {
        return Settings.MAX_SUBSCRIPTIONS;
    }

    @Override
    public String subscriptionUrl(int slot) {
        for (Settings.Subscription s : settings.subscriptions()) {
            if (s.slot == slot) {
                return s.url;
            }
        }
        return "";
    }

    @Override
    public int subscriptionHours(int slot) {
        for (Settings.Subscription s : settings.subscriptions()) {
            if (s.slot == slot) {
                return s.intervalHours;
            }
        }
        return Settings.DEFAULT_INTERVAL_HOURS;
    }

    @Override
    public String setSubscription(int slot, String url, int hours) {
        String clean;
        try {
            clean = Settings.normalizeSubscriptionUrl(this, url);
        } catch (IllegalArgumentException e) {
            return e.getMessage(); // nothing is saved and the cached node list stays
        }
        String old = null;
        for (Settings.Subscription s : settings.subscriptions()) {
            if (s.slot == slot) {
                old = s.url;
            }
        }
        settings.setSubscription(slot, clean, hours);
        if (old != null && !old.equals(clean)) {
            // The old subscription's node list holds its URL (often a token) and every node password.
            NodeStore.forgetSlot(getFilesDir(), slot);
        }
        return null;
    }

    @Override
    public boolean subscriptionEnabled(int slot) {
        for (Settings.Subscription s : settings.subscriptions()) {
            if (s.slot == slot) {
                return s.enabled;
            }
        }
        return true;
    }

    @Override
    public void setSubscriptionEnabled(int slot, boolean on) {
        settings.setSubscriptionEnabled(slot, on);
    }

    @Override
    public String subscriptionUpdated(int slot) {
        Settings.Subscription sub = null;
        for (Settings.Subscription s : settings.subscriptions()) {
            if (s.slot == slot) {
                sub = s;
            }
        }
        // A slot with no address, or a cache and a failure that belong to an older one, shows nothing of them.
        long t = sub == null ? 0 : NodeStore.updatedAt(getFilesDir(), sub);
        StringBuilder sb = new StringBuilder(t <= 0 ? getString(R.string.main_subscription_not_downloaded)
                : getString(R.string.main_subscription_updated, FilterStatusText.ago(this, t, System.currentTimeMillis())));
        int count = sub == null ? 0 : NodeStore.cachedCount(getFilesDir(), sub);
        if (count > 0) {
            sb.append(" · ").append(getResources().getQuantityString(R.plurals.main_subscription_nodes, count, count));
        }
        String error = sub == null ? null : NodeStore.lastError(sub);
        if (error != null) {
            sb.append('\n').append(getString(R.string.main_subscription_failed, error));
        }
        ImportSkips skips = sub == null ? null : NodeStore.lastSkips(getFilesDir(), sub);
        String skipText = skips == null ? "" : ImportSkipText.describe(this, skips);
        if (!skipText.isEmpty()) {
            sb.append('\n').append(skipText);
        }
        return sb.toString();
    }

    @Override
    public boolean updateSubscription(int slot, java.util.function.Consumer<Boolean> done) {
        return Filt3rVpnService.updateSubscriptionsNow(slot, done);
    }

    @Override
    public boolean failClosed() {
        return settings.failureMode() == FailureMode.FAIL_CLOSED;
    }

    @Override
    public void setFailClosed(boolean closed) {
        settings.setFailureMode(closed ? FailureMode.FAIL_CLOSED : FailureMode.FAIL_OPEN);
    }

    @Override
    public boolean testOnlyWhenCheap() {
        return settings.testOnlyWhenCheap();
    }

    @Override
    public void setTestOnlyWhenCheap(boolean on) {
        settings.setTestOnlyWhenCheap(on);
    }

    @Override
    public boolean bypassLan() {
        return settings.bypassLan();
    }

    @Override
    public void setBypassLan(boolean on) {
        settings.setBypassLan(on);
    }

    @Override
    public boolean fragmentHello() {
        return settings.fragmentHello();
    }

    @Override
    public void setFragmentHello(boolean on) {
        settings.setFragmentHello(on);
    }

    @Override
    public boolean allowAutomation() {
        return settings.allowAutomation();
    }

    @Override
    public void setAllowAutomation(boolean on) {
        settings.setAllowAutomation(on);
    }

    @Override
    public String automationKey() {
        return IntentGuard.automationKey(this);
    }

    @Override
    public void resetAutomationKey() {
        IntentGuard.resetAutomationKey(this);
    }

    @Override
    public boolean switchToFaster() {
        return settings.switchToFaster();
    }

    @Override
    public void setSwitchToFaster(boolean on) {
        settings.setSwitchToFaster(on);
    }

    @Override
    public String resolverName() {
        return settings.resolverName();
    }

    @Override
    public List<SettingsPanel.Resolver> resolvers() {
        List<SettingsPanel.Resolver> out = new ArrayList<>();
        out.add(new SettingsPanel.Resolver(Settings.DEFAULT_RESOLVER_NAME, Settings.DEFAULT_RESOLVER_STAMP, -1));
        for (ResolverStore.Info r : new ResolverStore(getFilesDir()).load()) {
            out.add(new SettingsPanel.Resolver(r.doh ? getString(R.string.settings_dns_resolver_doh, r.name) : r.name, r.stamp, r.millis));
        }
        return out;
    }

    @Override
    public void setResolver(String name, String stamp) {
        settings.setResolver(name, stamp);
    }

    @Override
    public String checkResolver(String stamp) throws IOException {
        return Filt3rVpnService.checkResolver(this, stamp);
    }

    @Override
    public String filterListUrl() {
        return settings.filterListUrl();
    }

    @Override
    public String setFilterListUrl(String text) {
        try {
            settings.setFilterListUrl(Settings.normalizeFilterUrls(this, text));
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    @Override
    public List<FilterCatalog.Entry> filterCatalog() {
        if (filterCatalog == null) {
            try (InputStream in = getAssets().open("dnsfilter.conf")) {
                filterCatalog = FilterCatalog.fromConf(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e); // the file ships in the APK: this is a broken build
            }
        }
        return filterCatalog;
    }

    @Override
    public boolean filterListEnabled(String id) {
        return enabledFilterLists().contains(id);
    }

    @Override
    public void setFilterListEnabled(String id, boolean on) {
        Set<String> ids = enabledFilterLists();
        if (on) {
            ids.add(id);
        } else {
            ids.remove(id);
        }
        settings.setEnabledFilterLists(ids);
    }

    /** The user's choice, or the lists dnsfilter.conf switches on if none was made. */
    private Set<String> enabledFilterLists() {
        Set<String> chosen = settings.enabledFilterLists();
        if (chosen != null) {
            return chosen;
        }
        Set<String> defaults = new HashSet<>();
        for (FilterCatalog.Entry entry : filterCatalog()) {
            if (entry.onByDefault) {
                defaults.add(entry.id);
            }
        }
        return defaults;
    }

    @Override
    public boolean ipBlockEnabled() {
        return settings.ipBlockEnabled();
    }

    @Override
    public void setIpBlockEnabled(boolean on) {
        settings.setIpBlockEnabled(on);
    }

    @Override
    public int listRefreshDays() {
        return settings.listRefreshDays();
    }

    @Override
    public void setListRefreshDays(int days) {
        settings.setListRefreshDays(days);
    }

    @Override
    public boolean queryLogEnabled() {
        return settings.queryLogEnabled();
    }

    @Override
    public void setQueryLogEnabled(boolean on) {
        settings.setQueryLogEnabled(on);
    }

    @Override
    public boolean restartAfterBoot() {
        return settings.restartAfterBoot();
    }

    @Override
    public void setRestartAfterBoot(boolean on) {
        settings.setRestartAfterBoot(on);
    }

    @Override
    public boolean historyEnabled() {
        return settings.historyEnabled();
    }

    @Override
    public void setHistoryEnabled(boolean on) {
        settings.setHistoryEnabled(on);
        if (!on) {
            NodeHistories.get(this).clear();
            NodeRankFile.delete(new File(getFilesDir(), Filt3rVpnService.RANKS_FILE));
        }
    }

    @Override
    public void clearHistory() {
        NodeHistories.get(this).clear();
        NodeRankFile.delete(new File(getFilesDir(), Filt3rVpnService.RANKS_FILE));
    }

    @Override
    public List<String> queryLines() {
        return QueryLogs.get(this).lines();
    }

    @Override
    public void clearQueryLog() {
        QueryLogs.get(this).clear();
        ConnectionLogs.get(this).clear();
    }

    @Override
    public void clearDnsLog() {
        QueryLogs.get(this).clear();
    }

    @Override
    public List<String> connectionLines() {
        return ConnectionLogs.get(this).lines();
    }

    @Override
    public void clearConnectionLog() {
        ConnectionLogs.get(this).clear();
    }

    @Override
    public void removeConnectionApps(Set<String> keys) {
        ConnectionLogs.get(this).removeApps(keys);
    }

    @Override
    public Set<String> removedApps(Set<String> keys) {
        PackageManager pm = getPackageManager();
        Set<String> gone = new HashSet<>();
        for (String key : keys) {
            if (key.indexOf(':') >= 0) {
                continue; // "uid:<n>" and "system:<name>" are not packages, so they cannot be told apart
            }
            try {
                pm.getPackageInfo(key, 0);
            } catch (PackageManager.NameNotFoundException e) {
                gone.add(key);
            }
        }
        return gone;
    }

    @Override
    public void removeQueryApps(Set<String> keys) {
        QueryLogs.get(this).removeApps(keys);
    }

    @Override
    public void exportQueryLog(boolean connections, boolean blocked, boolean allowed, java.util.function.Consumer<Boolean> done) {
        String kind = blocked && allowed ? "" : blocked ? "blocked-" : "allowed-";
        if (exportLines(connections, blocked, allowed).isEmpty()) {
            Messages.show(frame, getString(blocked && allowed ? R.string.main_export_nothing_to_save
                    : blocked ? R.string.main_export_no_blocked : R.string.main_export_no_allowed),
                    Snackbar.LENGTH_SHORT);
            done.accept(false);
            return;
        }
        exportConnections = connections;
        exportBlocked = blocked;
        exportAllowed = allowed;
        exportDone = done;
        // The system picker lets the user choose the folder and name; no storage permission is needed.
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "filt3r-" + (connections ? "connection-log-" : "query-log-") + kind + stamp + ".txt");
        startActivityForResult(pick, REQUEST_EXPORT_LOG);
    }

    @Override
    public Set<String> exemptApps() {
        return settings.exemptApps();
    }

    @Override
    public void setExemptApps(Set<String> packages) {
        settings.setExemptApps(packages);
    }

    // ---- firewall (AppsPanel.Backend) ----

    @Override
    public Map<String, AppRule> appRules() {
        return settings.appRules();
    }

    @Override
    public void setAppRule(Set<String> keys, AppRule rule) {
        settings.setAppRules(keys, rule);
        Filt3rVpnService.reloadFirewall();
    }

    @Override
    public void setAppRules(Map<String, AppRule> rules) {
        settings.saveAppRules(rules);
        Filt3rVpnService.reloadFirewall();
    }

    // ---- allow/block rules (OverridesDialog.Backend) ----

    @Override
    public List<UserOverrides.Entry> rules() throws IOException {
        return overrides.list();
    }

    @Override
    public Boolean ruleFor(String host) throws IOException {
        return overrides.find(host);
    }

    @Override
    public String setRule(String host, boolean allow) throws IOException {
        return overrides.set(host, allow);
    }

    @Override
    public void removeRule(String host) throws IOException {
        overrides.remove(host);
    }

    @Override
    public String setAnswer(String host, String ip) throws IOException {
        return overrides.setAnswer(host, ip).host;
    }

    @Override
    public void removeAnswer(String host) throws IOException {
        overrides.removeAnswer(host);
    }

    @Override
    public boolean toolbarPinned() {
        return settings.toolbarPinned();
    }

    @Override
    public void setToolbarPinned(boolean pinned) {
        settings.setToolbarPinned(pinned);
        if (toolbar != null) toolbar.setAutoHide(!pinned);
    }

    @Override
    public String toolbarStyle() {
        return settings.toolbarStyle();
    }

    @Override
    public void setToolbarStyle(String style) {
        settings.setToolbarStyle(style);
        recreate();
    }

    @Override
    public void recreateScreen() {
        recreate();
    }

    @Override
    public String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    @Override
    public String diagnostics() {
        int working = 0;
        int blacklisted = 0;
        int untested = 0;
        NodeInfo current = null;
        for (NodeInfo n : Filt3rVpnService.nodeStatus()) {
            if (n.state == NodeInfo.State.WORKING) {
                working++;
            } else if (n.state == NodeInfo.State.BLACKLISTED) {
                blacklisted++;
            } else {
                untested++;
            }
            if (n.current) {
                current = n;
            }
        }
        int slotsUsed = 0;
        int slotsOn = 0;
        for (Settings.Subscription s : settings.subscriptions()) {
            slotsUsed++;
            if (s.enabled) {
                slotsOn++;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("filt3r ").append(version()).append('\n');
        sb.append("Android ").append(android.os.Build.VERSION.RELEASE).append(" (API ")
                .append(android.os.Build.VERSION.SDK_INT).append("), ")
                .append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n');
        sb.append("Tunnel: ").append(TunnelState.get()).append('\n');
        sb.append("Nodes: ").append(working).append(" working, ").append(untested).append(" untested, ")
                .append(blacklisted).append(" blocked\n");
        if (current != null) {
            sb.append("Current node: ").append(current.medianMs).append(" ms, IPv6 ")
                    .append(current.ipv6 == null ? "unknown" : current.ipv6 ? "yes" : "no").append('\n');
        }
        sb.append("Subscriptions: ").append(slotsUsed).append(" set, ").append(slotsOn).append(" on\n");
        sb.append("Failure mode: ").append(settings.failureMode()).append('\n');
        sb.append("Query log: ").append(settings.queryLogEnabled() ? "on" : "off").append('\n');
        sb.append("Toolbar: ").append(settings.toolbarStyle()).append('\n');
        sb.append("Filters: ").append(filterStatus()).append('\n');
        long[] bypass = Filt3rVpnService.dnsBypassCounts();
        if (bypass != null) {
            sb.append("DNS around the filter: ").append(bypass[0]).append(" TCP port 53, ")
                    .append(bypass[1]).append(" DNS-over-TLS\n");
        }
        long local = Filt3rVpnService.localConnections();
        if (local >= 0) {
            sb.append("LAN bypass: ").append(settings.bypassLan() ? "on" : "off")
                    .append(", local connections that reached the tunnel: ").append(local).append('\n');
        }
        String crash = CrashLog.read(this);
        if (crash != null) {
            sb.append("\nLast crash:\n").append(crash.replaceAll("(?i)https?://\\S+", "<address>")).append('\n');
        }
        return sb.toString();
    }

    @Override
    public List<String> selfCheck() {
        return SelfCheck.run(this, settings);
    }

    @Override
    public String filterStatus() {
        return FilterStatusText.describe(this, FilterStatus.get(), running(), System.currentTimeMillis(), true);
    }

    @Override
    public String ipBlockStatus() {
        return Filt3rVpnService.ipBlockStatus();
    }

    @Override
    public boolean updateFilters() {
        return Filt3rVpnService.updateFilters();
    }

    @Override
    public int source(Node node) {
        return NodeStore.sourceOf(node);
    }

    @Override
    public int sourceCount() {
        return NodeStore.sourceCount();
    }

    @Override
    public int addManualNode(Node node) {
        // A link without a name gets its address as the name, so the list row is not blank.
        Node named;
        try {
            named = node.name.isEmpty() ? node.withName(node.host) : node;
        } catch (IllegalArgumentException e) { // the link would be too long with that name
            return NodesPanel.Backend.ADD_FAILED;
        }
        try {
            if (!ManualNodes.add(getFilesDir(), named)) {
                return NodesPanel.Backend.ADD_DUPLICATE;
            }
        } catch (IOException e) {
            return NodesPanel.Backend.ADD_FAILED;
        }
        Filt3rVpnService.reloadNodes(named);
        return NodesPanel.Backend.ADD_OK;
    }

    @Override
    public void removeManualNode(Node node) {
        try {
            ManualNodes.remove(getFilesDir(), node);
        } catch (IOException e) {
            Messages.show(frame, getString(R.string.nodes_add_failed));
            return;
        }
        Filt3rVpnService.reloadNodes(null);
    }

    // ---- Appearance (SettingsPanel.Backend). Colour changes restart the activity; the panel reopens. ----

    @Override
    public int themeMode() {
        return settings.themeMode();
    }

    @Override
    public void setThemeMode(int mode) {
        settings.setThemeMode(mode);
        // The system restarts the activity itself when the night mode really changes.
        getSystemService(android.app.UiModeManager.class).setApplicationNightMode(mode);
    }

    @Override
    public boolean pureBlack() {
        return settings.pureBlack();
    }

    @Override
    public void setPureBlack(boolean on) {
        settings.setPureBlack(on);
        recreate();
    }

    @Override
    public String colorScheme() {
        return settings.colorScheme();
    }

    @Override
    public void setColorScheme(String scheme) {
        settings.setColorScheme(scheme);
        recreate();
    }

    @Override
    public int seedColor() {
        return settings.seedColor();
    }

    @Override
    public void setSeedColor(int argb) {
        settings.setSeedColor(argb);
        recreate();
    }
}
