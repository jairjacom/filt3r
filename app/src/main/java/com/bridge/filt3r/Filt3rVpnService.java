package com.bridge.filt3r;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.net.IpPrefix;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.FileObserver;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import com.bridge.filt3r.core.dns.DohBootstrapResolver;
import com.bridge.filt3r.core.dns.NameResolver;
import com.bridge.filt3r.core.dns.ResolverUnreachableException;
import com.bridge.filt3r.core.dns.UpstreamNameResolver;
import com.bridge.filt3r.core.dnscrypt.DnsCryptStamp;
import com.bridge.filt3r.core.dnscrypt.DnsCryptUpstream;
import com.bridge.filt3r.core.dnscrypt.MinisignVerifier;
import com.bridge.filt3r.core.dnscrypt.ResolverList;
import com.bridge.filt3r.core.dnscrypt.ResolverStamp;
import com.bridge.filt3r.core.dnscrypt.ResolverTester;
import com.bridge.filt3r.core.filter.DNSFilterManager;
import com.bridge.filt3r.core.filter.DNSResolver;
import com.bridge.filt3r.core.filter.DNSResponsePatcher;
import com.bridge.filt3r.core.filter.IpBlockList;
import com.bridge.filt3r.core.firewall.ExemptTunnel;
import com.bridge.filt3r.core.firewall.FirewallPolicy;
import com.bridge.filt3r.core.firewall.Verdict;
import com.bridge.filt3r.core.http.HttpsFetcher;
import com.bridge.filt3r.core.http.IpLookup;
import com.bridge.filt3r.core.nodes.FailoverDialer;
import com.bridge.filt3r.core.nodes.FailoverUpstream;
import com.bridge.filt3r.core.nodes.NodeHealth;
import com.bridge.filt3r.core.nodes.NodeInfo;
import com.bridge.filt3r.core.nodes.NodeManager;
import com.bridge.filt3r.core.nodes.NodeRankFile;
import com.bridge.filt3r.core.nodes.NodeTester;
import com.bridge.filt3r.core.nodes.PermanentKeyFile;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.socks.AppSocket;
import com.bridge.filt3r.core.socks.DirectDialer;
import com.bridge.filt3r.core.socks.FailureMode;
import com.bridge.filt3r.core.socks.FragmentingDialer;
import com.bridge.filt3r.core.socks.Socks5Bridge;
import com.bridge.filt3r.core.socks.SocketProtector;
import com.bridge.filt3r.core.util.AddressNames;
import com.bridge.filt3r.core.util.AppId;
import com.bridge.filt3r.core.util.ConnectionLog;
import com.bridge.filt3r.core.util.DnsAnswers;
import com.bridge.filt3r.core.util.ExecutionEnvironment;
import com.bridge.filt3r.core.util.NameCache;
import com.bridge.filt3r.core.util.QueryLog;
import com.bridge.filt3r.core.util.StartScope;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import hev.htproxy.TProxyService;

public class Filt3rVpnService extends VpnService {

    private static final String TAG = "filt3r";
    private static final String ADDRESS_V4 = "10.0.2.15";
    private static final String ADDRESS_V6 = "fdc8:1095:91e1:aaaa:aaaa:aaaa:aaaa:aaa2";
    private static final byte[] DNS_V4_BYTES = {10, 10, 10, 10};
    private static final ThreadLocal<AppId> queryApp = new ThreadLocal<>();
    private final AppOwner owners = new AppOwner(this);
    /** The phone's own DNS on the real network, for an Exempt app that has a rule (ADR 0006). */
    private final SystemDns systemDns = new SystemDns(this);
    /** The firewall's decision (ADR 0005). Rules are loaded from settings at each start and when the user changes one. */
    private final FirewallPolicy firewall = new FirewallPolicy(new FirewallPolicy.Environment() {
        @Override
        public boolean metered() {
            // This app is outside the tunnel, so its active network is the real one, not the VPN.
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            return cm == null || cm.isActiveNetworkMetered();
        }

        @Override
        public boolean deviceLocked() {
            KeyguardManager km = getSystemService(KeyguardManager.class);
            return km != null && km.isKeyguardLocked();
        }
    });
    /** Which names each app resolved lately, so a connection to an IP can be logged by name. */
    private final NameCache hostNames = new NameCache(System::currentTimeMillis);
    /**
     * Which name was answered for each IP, whichever app asked (in memory, ten minutes, reset with the service). It only
     * dresses up a connection line with a name and an app guess; it never takes part in a firewall verdict (ADR 0009).
     */
    private final AddressNames addressNames = new AddressNames(System::currentTimeMillis);
    /** Asks Android who owns each connection, off the connect path. When it falls behind, new connections go unlogged rather than slow the tunnel. */
    private final ThreadPoolExecutor ownerLookups = newOwnerLookups();
    /** What the firewall already found out about the owner of a refused flow, by flow; the log reads it instead of asking again. Entries leave when their line is written; the map is cleared past 1000 entries and with the service. */
    private final ConcurrentHashMap<String, AppOwner.Result> refusedOwners = new ConcurrentHashMap<>();
    private static final String DNS_V4 = "10.10.10.10";
    private static final InetSocketAddress DNS_REMOTE = new InetSocketAddress(InetAddresses.parseNumericAddress(DNS_V4), 53);
    static final String ACTION_REFRESH_RESOLVERS = "com.bridge.filt3r.REFRESH_RESOLVERS";
    // The official DNSCrypt list (what dnscrypt-proxy reads) and its minisign public key.
    private static final String RESOLVER_LIST_URL =
            "https://raw.githubusercontent.com/DNSCrypt/dnscrypt-resolvers/master/v3/public-resolvers.md";
    private static final String RESOLVER_LIST_KEY = "RWQf6LRCGA9i53mlYecO4IzT51TGPpvWucNSCh1CBM0QTaLn73Y7GFO3";
    private static final long RESOLVER_LIST_MAX_AGE_MS = 7L * 24 * 3600 * 1000;
    private static final long RESOLVER_TEST_TIMEOUT_S = 240; // the official list has about 500 DNSCrypt and DoH entries
    private static final long FIRST_MAINTENANCE_MIN = 2;
    private static final int MTU = 1500;
    private static final long CONFIG_BACKSTOP_MS = 5000;
    static final String ACTION_STOP = "com.bridge.filt3r.STOP";
    static final String ACTION_RESTART = "com.bridge.filt3r.RESTART";
    static final String ACTION_PAUSE = "com.bridge.filt3r.PAUSE";
    static final String ACTION_RESUME = "com.bridge.filt3r.RESUME";
    static final String EXTRA_MINUTES = "minutes";
    static final String EXTRA_FROM_BOOT = "from_boot";
    static final int NOTIFICATION_PAUSE_MINUTES = 15;
    private static final String CHANNEL_ID = "tunnel";
    private static final int NOTIFICATION_ID = 1;
    private static final String BOOTSTRAP_DOH = "https://1.1.1.1/dns-query";
    private static final int START_ROUNDS = 2;          // test rounds before giving up on a start
    private static final int START_ROUND_NODES = 40;    // random nodes tested per start round
    private static final int START_ROUND_TOP = 10;      // best-ranked saved nodes re-tested in the first start round
    private static final long START_GRACE_MS = 1_500;   // after the first node answers, wait this long for the rest of the round
    static final String RANKS_FILE = "node_ranks.txt";  // saved node ranking, in the files dir
    static final String CERT_BLACKLIST_FILE = "node_cert_blacklist.txt"; // nodes whose certificate check failed, in the files dir
    private static final int RANKS_MIN = 10;            // best nodes always written to the ranking file
    private static final int RANKS_MAX = 50;            // plus every fast node, up to this (= NodeRankFile.MAX_LINES)
    private static final int FAST_RETEST_MAX = 30;      // fast nodes put first in every node round
    private static final long SWEEP_FIRST_S = 60;       // first full-scan step after the tunnel is up
    private static final long SWEEP_STEP_S = 5 * 60;    // one full-scan batch every step
    private static final long SWEEP_WINDOW_MS = 15 * 60_000L; // every node tried within this (spreads the batches)
    private static final long SWEEP_REPEAT_MS = 24 * 3_600_000L; // next full scan after this
    private static final int SWEEP_MAX_BATCH = 75;      // nodes per full-scan step, at most
    private static final int SWEEP_THREADS = 16;        // 75 nodes must fit the 40 s round cap; untested ones are retried next step
    private static final int SLOW_SWITCH_CHECK = 3;     // fast nodes re-tested before leaving a slow node
    private static final long SLOW_SWITCH_GAIN_MS = 100; // the fast node must be this much quicker
    private static final int SETTLE_TOP = 3;            // best nodes re-tested right after a start
    private static final long NET_RETEST_DELAY_S = 10;  // wait after a network change (debounces flaps)
    private static final int TEST_THREADS = 16;
    private static final int ROUND_TOP = 10;            // best-ranked nodes re-tested (hourly) and speed-tested (on re-test)
    private static final int ROUND_EXPLORE = 5;         // hourly: least recently tested others
    private static final long MAINTENANCE_MIN = 60;
    private static final Random RANDOM = new Random();
    private static final long FILTER_WAIT_S = 30;
    private static final long RECOVERY_FIRST_S = 30;   // no node: wait before the second search
    private static final long RECOVERY_MAX_S = 600;
    private static final Object CERT_BLACKLIST_LOCK = new Object();

    /**
     * Writes the nodes blacklisted after a failed certificate check, so a reconnect does not test them again.
     * A manager that has no nodes yet (the first download is still running) is skipped: it would erase the file.
     */
    private static void saveCertBlacklist(File filesDir, NodeManager manager) {
        if (manager.size() == 0) {
            return;
        }
        synchronized (CERT_BLACKLIST_LOCK) {
            try {
                PermanentKeyFile.write(new File(filesDir, CERT_BLACKLIST_FILE), manager.exportPermanent());
            } catch (IOException e) {
                Log.w(TAG, "certificate blacklist save failed: " + e);
            }
        }
    }

    private final SocketProtector protector = new SocketProtector() {
        @Override
        public boolean protect(Socket socket) {
            return Filt3rVpnService.this.protect(socket);
        }
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile ParcelFileDescriptor tun;
    private volatile ParcelFileDescriptor heldTun; // the previous interface, kept (with nobody reading it, so traffic is dropped) until a restart has a new one
    private volatile Set<String> tunnelOutside = Collections.emptySet(); // the Exempt apps the running tunnel leaves out; see reloadFirewall
    private volatile boolean restartQueued; // a rule-driven restart is on its way; set on the main thread, cleared when it arrives
    private volatile Socks5Bridge bridge;
    private File config;
    private FileObserver configObserver;
    /** One filter start: DNS waits on {@code ready}, and {@code ok} is set only by that start's own init. */
    private static final class FilterGate {
        final CountDownLatch ready = new CountDownLatch(1);
        volatile boolean ok;
    }

    private volatile FilterGate filterGate = new FilterGate(); // never opened: DNS fails closed until a start opens one
    private static volatile Filt3rVpnService instance;
    private static final AtomicLong dnsBlocked = new AtomicLong();
    private static final AtomicLong dnsAllowed = new AtomicLong();
    private static final AtomicReference<String> notice = new AtomicReference<>();
    private static final AtomicBoolean resolverFailed = new AtomicBoolean();
    private static volatile long baseUp; // hev counters at the last "reset session counters"
    private static volatile long baseDown;
    private final Object historyLock = new Object();
    private String historyLastKey; // the node last written to the node history; null at a fresh start
    private static volatile String ipBlockStatus = "";
    private static volatile String[] resolverInfo; // {name, ip} of the DNS resolver in use, null while down

    /** What the current start owns. A stop closes it and installs a fresh one, so a closed scope means "stale". */
    private volatile StartScope scope = new StartScope();
    /** Guards the hand-over of every resource a start creates, against stopEverything. */
    private final Object lock = new Object();
    /** Filter init and stop, one at a time and in order, off the main thread; shared by every service instance. */
    private static final ExecutorService FILTER_LIFE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "filter-life");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile ScheduledExecutorService refresher; // subscription and resolver-list downloads
    private volatile HttpsFetcher bootstrapFetcher;      // first-run subscription download, direct
    private volatile NodeTester.Round searchRound;       // the start search's running round, until the runtime owns it; reset by stopEverything
    private volatile HttpsFetcher filterFetcher;         // filter-list downloads through the node
    private volatile boolean starting;
    private volatile boolean fromBoot;   // this start came from the boot receiver; set at each real start, so a later restart or connect clears it
    private volatile ScheduledExecutorService maintenance;
    private volatile NodeManager nodes;
    private volatile NodeTester nodeTester;
    private ConnectivityManager.NetworkCallback networkCallback; // guarded by this
    private volatile DNSResolver dnsResolver;
    private volatile NodeRuntime runtime;
    private volatile boolean quietSwitch; // a deliberate settle switch: no notice

    private final TunnelState.Listener widgetListener = state -> {
        Filt3rWidget.refresh(this);
        Shortcuts.publish(this);
    };

    /** A locked phone closes the connections a "block when locked" rule now refuses. */
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // The keyguard may lock a moment after the screen goes off, so ask again after a short wait.
            handler.postDelayed(Filt3rVpnService.this::recheckOpenFlows, 1500);
        }
    };

    @Override
    public void onCreate() {
        CrashLog.install(this);
        instance = this;
        TunnelState.register(widgetListener);
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, getString(R.string.vpn_channel_name), NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (intent == null && prepare(this) != null) {
            // Restarted by the system after the process died, but VPN consent has gone (another VPN
            // app took over): there is nothing to start, and trying would fail again and again.
            new Settings(this).setWantsRunning(false); // consent has gone because another VPN app took over: do not report it as a failed reconnect at boot
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            new Settings(this).setWantsRunning(false); // the user disconnected: a reboot must not bring it back
            shutdown(TunnelState.State.STOPPED);
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action) || ACTION_RESUME.equals(action)) {
            if (tun != null && TunnelState.get() == TunnelState.State.RUNNING) {
                setPause(ACTION_PAUSE.equals(action)
                        ? intent.getIntExtra(EXTRA_MINUTES, NOTIFICATION_PAUSE_MINUTES) : 0);
            }
            return tun != null ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_REFRESH_RESOLVERS.equals(action)) {
            NodeRuntime r = runtime;
            ScheduledExecutorService ref = refresher;
            if (r != null && ref != null) {
                try {
                    ref.execute(() -> r.refreshResolvers(true));
                } catch (RejectedExecutionException e) {
                    // stopped just now
                }
            }
            return tun != null ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) {
            restartQueued = false;
            stopEverything(true); // keep the old interface so nothing leaks while the new one is prepared
        }
        // Touching the class loads libhev-socks5-tunnel.so; JNI_OnLoad then
        // registers the natives, so this call proves the library is usable.
        Log.i(TAG, "hev loaded, running=" + TProxyService.TProxyIsRunning());
        if (tun != null || starting) {
            return START_STICKY;
        }
        startForeground(NOTIFICATION_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
        TunnelState.set(TunnelState.State.STARTING);
        new Settings(this).setWantsRunning(true);
        fromBoot = intent != null && intent.getBooleanExtra(EXTRA_FROM_BOOT, false);
        BootReceiver.cancelNotice(this); // a "did not reconnect" notice is stale now
        starting = true;
        StartScope startScope = scope;
        worker.execute(() -> startTunnel(startScope));
        return START_STICKY;
    }

    /**
     * Runs on the worker thread: finding a working node can take many seconds (a subscription
     * download and a test round), so it must not block the main thread.
     */
    private void startTunnel(StartScope scope) {
        NodeTester.Round startRound = null; // the start round, until the runtime takes it over
        try {
            resolverFailed.set(false);
            ExecutionEnvironment.setEnvironment(new FilterEnvironment(this));
            DirectDialer direct = new DirectDialer(protector);
            DnsCryptStamp testStamp = DnsCryptStamp.parse(Settings.DEFAULT_RESOLVER_STAMP);
            Settings settings = new Settings(this);
            // Node connects, node tests and the first downloads use the TLS view; bypass flows keep the plain `direct`.
            FragmentingDialer nodeDirect = new FragmentingDialer(direct, settings::fragmentHello);
            QueryLog queryLog = QueryLogs.get(this);
            NodeStore store = new NodeStore(getFilesDir(), settings.activeSubscriptions(), settings.hiddenNodes(),
                    settings::subscriptionUrl);
            // elapsedRealtime keeps counting while the phone sleeps, so a blacklisting does not outlive its time.
            NodeManager manager = new NodeManager(node -> onCurrentNodeChanged(node), SystemClock::elapsedRealtime,
                    System::currentTimeMillis);
            manager.setDiagnostics(line -> Log.i(TAG, line));
            manager.setPinListener((gone, dead) -> {
                settings.setPinnedNode(null);
                if (dead) {
                    notice.set(getString(R.string.vpn_notice_pinned_node_stopped, gone.name));
                }
            });
            manager.restorePin(settings.pinnedNode());
            // Everything a start creates is handed over under the lock, and only if no stop came
            // meanwhile; otherwise it would outlive the stop (see stopEverything).
            synchronized (lock) {
                if (scope.isClosed()) {
                    return;
                }
                dnsBlocked.set(0);
                dnsAllowed.set(0);
                baseUp = 0;
                baseDown = 0;
                TrafficHistory.clear(System.currentTimeMillis());
                synchronized (historyLock) {
                    historyLastKey = null;
                }
                DNSResponsePatcher.setObserver((host, blocked) -> {
                    (blocked ? dnsBlocked : dnsAllowed).incrementAndGet();
                    AppId app = queryApp.get();
                    queryLog.add(host, blocked, app == null ? null : app.label(), app == null ? null : app.key());
                });
                nodes = manager;
                synchronized (lastNodeLock) {
                    lastNode = null;
                    lastPinned = false;
                }
                watchNetwork(manager);
            }

            List<Node> list = store.load();
            if (store.anySubscriptionWithoutNodes()) {
                // First run of a subscription: no node is up, so this download goes out directly (the
                // bootstrap cost). It also runs when the user's own nodes exist, otherwise a newly added
                // subscription would never be read while those nodes are the only ones tried.
                DohBootstrapResolver doh = new DohBootstrapResolver(BOOTSTRAP_DOH, nodeDirect.forTls());
                boolean[] resolverDown = {false}; // the resolver, not the subscription server, was the problem
                NameResolver bootstrap = host -> {
                    try {
                        return doh.resolve(host);
                    } catch (ResolverUnreachableException e) {
                        resolverDown[0] = true;
                        throw e;
                    }
                };
                HttpsFetcher first = new HttpsFetcher(nodeDirect.forTls(), bootstrap);
                synchronized (lock) {
                    if (scope.isClosed()) {
                        return; // stopped before the download began
                    }
                    bootstrapFetcher = first; // stopEverything cancels it
                }
                try {
                    // With nodes on hand, a subscription that already failed is left to the update through the node.
                    store.updateMissing(first, bootstrap, list.isEmpty());
                } catch (IOException e) {
                    if (list.isEmpty()) {
                        resolverFailed.set(resolverDown[0]);
                        throw e;
                    }
                    Log.w(TAG, "first subscription download failed, starting with the nodes we have: " + e.getMessage());
                }
                list = store.load();
                PermanentKeyFile.delete(new File(getFilesDir(), CERT_BLACKLIST_FILE)); // new subscription nodes get a fresh chance
            }
            if (list.isEmpty()) {
                throw new IOException("no nodes: add a subscription URL in Settings and switch it on");
            }
            Map<String, Long> certBlacklisted = PermanentKeyFile.read(new File(getFilesDir(), CERT_BLACKLIST_FILE));
            manager.setNodes(list);
            manager.restorePermanent(certBlacklisted); // right after setNodes: saveCertBlacklist skips a manager with no nodes
            manager.restoreRanks(NodeRankFile.read(new File(getFilesDir(), RANKS_FILE), System.currentTimeMillis()));
            settings.setPinnedNode(manager.pinnedKey()); // forget a pin whose node left the list
            NodeTester tester = new NodeTester(nodeDirect, testStamp, DnsCryptStamp.parse(Settings.DEFAULT_RESOLVER_STAMP_V6));
            synchronized (lock) {
                if (scope.isClosed()) {
                    return;
                }
                nodeTester = tester; // before the rounds: the first current node triggers an IPv6 probe
            }
            // The start round blacklists nodes before the logging listener below is set; save from the first test on.
            manager.setBlacklistListener((node, verifiedDead, wasCurrent, wasPinned, strikes) ->
                    saveCertBlacklist(getFilesDir(), manager));
            for (int round = 0; round < START_ROUNDS && manager.current() == null; round++) {
                NodeTester.Round r = tester.startRound(manager,
                        manager.pickForTest(round == 0 ? START_ROUND_TOP : 0, START_ROUND_NODES, RANDOM), TEST_THREADS);
                synchronized (lock) {
                    if (scope.isClosed()) {
                        r.cancel(); // a stop or restart came first: it did not see this round
                        return;
                    }
                    searchRound = r; // stopEverything cancels it, so a restart does not wait out the round
                }
                boolean found = r.awaitFirstSuccess(START_GRACE_MS);
                manager.selectBest();
                if (found) {
                    startRound = r;
                    break;
                }
                r.awaitDone();
                if (scope.isClosed()) {
                    return;
                }
            }
            if (scope.isClosed()) {
                if (startRound != null) {
                    startRound.cancel();
                }
                return;
            }
            if (manager.current() == null) {
                throw new IOException("no working node found");
            }
            Log.i(TAG, "start round done: " + manager.summary());

            FailoverDialer viaNode = new FailoverDialer(manager, nodeDirect);
            NodeHealth health = new NodeHealth(manager, tester);
            manager.setFailureListener(health::onCurrentFailed);
            manager.setBlacklistListener((node, verifiedDead, wasCurrent, wasPinned, strikes) -> {
                Log.i(TAG, "blacklisted " + node.name + ": " + (verifiedDead ? "failover check found it dead" : "3 failures in a row")
                        + ", current=" + wasCurrent + ", pinned=" + wasPinned + ", strike " + strikes);
                saveCertBlacklist(getFilesDir(), manager);
            });
            UpstreamNameResolver names = new UpstreamNameResolver(new DnsCryptUpstream(testStamp, viaNode));
            HttpsFetcher listFetcher = new HttpsFetcher(viaNode, names);
            ResolverStamp dnsStamp = parseStampOrDefault(settings.resolverStamp());
            FailoverUpstream upstream = new FailoverUpstream(manager, dnsStamp.upstream(viaNode, names), health);
            // DNS goes through the node and the filter, whatever the failure mode; the one exception is an Exempt app a rule lets through.
            DNSResolver resolver = new DNSResolver(upstream);
            Socks5Bridge b = new Socks5Bridge(DNS_V4_BYTES, (client, query) -> {
                // The owner is asked only when the log will keep it or a firewall rule needs it.
                boolean logging = settings.queryLogEnabled();
                boolean needsOwner = firewall.needsOwner(); // read once: a rule saved between lookup and verdict must not refuse an unlooked-up flow
                AppId owner = logging || needsOwner ? owners.owner(client, DNS_REMOTE) : null;
                Verdict verdict = needsOwner ? firewallVerdict(owner) : Verdict.ALLOW;
                if (verdict.refusal() != null) {
                    if (logging) {
                        queryLog.addRefused(query, owner == null ? null : owner.label(),
                                owner == null ? null : owner.key(), verdict.refusal());
                    }
                    return DNSResolver.refused(query); // a blocked app does not even resolve names
                }
                if (verdict.isDirect()) {
                    return systemDns.resolve(query); // an Exempt app a rule lets through keeps its real DNS, unfiltered
                }
                awaitFilter();
                // hev names no app: the label is "tunnel", as before
                String label = client == null ? "tunnel" : client.toString();
                // The observer reads the app inside resolve().
                AppId app = logging ? owner : null;
                queryApp.set(app);
                try {
                    byte[] answer = resolver.resolve(label, query);
                    if (logging) {
                        rememberNames(app, answer);
                    }
                    return answer;
                } finally {
                    queryApp.remove();
                }
            }, viaNode, direct, DNSResponsePatcher::isPaused);
            b.setConnectionGate((client, dest, port) -> {
                boolean needsOwner = firewall.needsOwner();
                AppOwner.Result found = needsOwner ? owners.lookup(client, new InetSocketAddress(dest, port)).forTcp() : null;
                AppId owner = found == null ? null : found.app;
                Verdict verdict = needsOwner ? firewallVerdict(owner) : Verdict.ALLOW;
                if (verdict.refusal() != null && found != null && settings.queryLogEnabled()) {
                    // The refused socket is closed by the time the log looks, and Android then names the wrong owner or none.
                    if (refusedOwners.size() > 1000) {
                        refusedOwners.clear();
                    }
                    refusedOwners.put(flowKey(client, dest, port), found);
                }
                return verdict; // refused, or direct for an Exempt app a rule does not refuse now, or allowed
            });
            b.setFailureMode(settings.failureMode());
            loadFirewall(settings);
            b.setConnectionListener((client, dest, port, blocked, reason) -> {
                if (!settings.queryLogEnabled()) {
                    return;
                }
                if (blocked) {
                    // hev closes a refused socket right after the answer, and Android cannot name the owner
                    // of a closed socket, so this one is looked up now. The flow is refused anyway.
                    logConnection(client, dest, port, true, reason);
                } else {
                    ownerLookups.execute(() -> logConnection(client, dest, port, false, reason));
                }
            });
            synchronized (lock) {
                if (scope.isClosed()) {
                    if (startRound != null) {
                        startRound.cancel();
                    }
                    return;
                }
                // Filter lists are downloaded through the node, never directly. The filter starts only
                // now, because its first run downloads the lists and needs a working node.
                DNSFilterManager.setUrlOpener(listFetcher::stream);
                DNSFilterManager.setFilterListOverride(LocalLists.withHostLists(this, settings.filterListUrl()));
                DNSFilterManager.setEnabledLists(settings.enabledFilterLists());
                DNSFilterManager.setReloadIntervalDays(settings.listRefreshDays());
                filterFetcher = listFetcher;
                startFilter();
                resolverInfo = new String[] {settings.resolverName(), dnsStamp.endpoint()};
                dnsResolver = resolver;
                scope.adopt(health::close);
                bridge = b;
                applyIpv6();
                b.start();
            }

            Builder builder = new Builder()
                    .setSession("filt3r")
                    .setMtu(MTU)
                    .setBlocking(true)
                    .addAddress(ADDRESS_V4, 24)
                    .addAddress(ADDRESS_V6, 64)
                    .addRoute("0.0.0.0", 0)
                    .addRoute("::", 0)
                    .addDnsServer(DNS_V4)
                    .addDisallowedApplication(getPackageName());
            if (settings.bypassLan()) {
                bypassLocalNetworks(builder);
            }
            // Exempt apps skip the tunnel (real IP, real DNS) unless a box is ticked for them: then the rule has to reach them.
            Set<String> outside = ExemptTunnel.outside(exemptGroupMap(settings.exemptApps()), settings.appRules());
            for (String pkg : outside) {
                try {
                    builder.addDisallowedApplication(pkg);
                } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                    Log.w(TAG, "exempt app is not installed, skipped");
                }
            }
            tunnelOutside = outside;
            // On a restart the old interface is still open; establish() replaces it without a gap.
            ParcelFileDescriptor established = builder.establish();
            if (established == null) {
                throw new IOException("establish() returned null: VPN consent revoked");
            }
            synchronized (lock) {
                if (scope.isClosed()) {
                    closeQuietly(established);
                    if (startRound != null) {
                        startRound.cancel();
                    }
                    return;
                }
                tun = established;
                closeQuietly(heldTun);
                heldTun = null;
                Log.i(TAG, "tunnel established, fd=" + established.getFd());

                writeConfig();
                if (!TProxyService.TProxyStartService(config.getAbsolutePath(), established.getFd())) {
                    throw new IOException("TProxyStartService failed");
                }
                Log.i(TAG, "hev started, bridge on loopback");
                startMaintenance(manager, tester, store, viaNode, testStamp, startRound);
                if (settings.ipBlockEnabled()) {
                    ipBlockStatus = getString(R.string.vpn_ip_block_downloading);
                    startIpBlock(scope, listFetcher, TimeUnit.DAYS.toMillis(settings.listRefreshDays()));
                } else {
                    ipBlockStatus = "";
                }
                starting = false;
                // A box ticked while this start ran was too late for its builder: look again now that it is over.
                handler.post(() -> restartIfExemptSetChanged(new Settings(this)));
                TunnelState.set(TunnelState.State.RUNNING);
                handler.postDelayed(sampleTick, TrafficHistory.INTERVAL_MS);
                // the running notification carries the Pause action, which the starting one does not
                getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
            }
        } catch (IOException | android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            if (startRound != null) {
                startRound.cancel(); // the runtime does not own it yet
            }
            if (!scope.isClosed()) {
                Log.e(TAG, "start failed: " + e.getMessage());
                handler.post(() -> {
                    if (scope.isClosed()) {
                        return; // a restart began meanwhile: this failure belongs to the start it replaced
                    }
                    if (heldTun != null && new Settings(this).failureMode() == FailureMode.FAIL_CLOSED) {
                        blockAfterFailedRestart();
                    } else {
                        if (fromBoot) {
                            BootReceiver.notifyNotReconnected(this); // the boot start began but found no node (often: no network yet)
                        }
                        shutdown(TunnelState.State.FAILED);
                    }
                });
            }
        }
    }

    private static void closeQuietly(ParcelFileDescriptor fd) {
        if (fd != null) {
            try {
                fd.close();
            } catch (IOException e) {
                Log.w(TAG, "close failed", e);
            }
        }
    }

    /** The user's resolver, or the built-in one if the saved stamp cannot be read. */
    private static ResolverStamp parseStampOrDefault(String stamp) {
        try {
            return ResolverStamp.parse(stamp);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "saved resolver is not usable, using the default");
            return DnsCryptStamp.parse(Settings.DEFAULT_RESOLVER_STAMP);
        }
    }

    /** The device moved to another network: certificate blacklistings seen on the old one end, here and in the saved file. */
    private void certificateNetworkChanged(NodeManager manager) {
        manager.networkChanged();
        saveCertBlacklist(getFilesDir(), manager);
    }

    /**
     * Tells the manager when the device loses or regains its network, so an outage is not counted
     * as every node failing. Our own app is excluded from the VPN, so the default network seen
     * here is the real one.
     */
    private synchronized void watchNetwork(NodeManager manager) {
        unwatchNetwork();
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) {
            return;
        }
        AtomicReference<Network> last = new AtomicReference<>();
        // While our tunnel is up, the default network is the tunnel itself; its transports follow the
        // real network underneath (Wi-Fi, mobile, ethernet). A change there is what we re-test on.
        AtomicInteger transports = new AtomicInteger(-1); // -1: nothing seen yet
        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                Network previous = last.getAndSet(n);
                manager.setOnline(true);
                if (previous != null && !previous.equals(n)) {
                    certificateNetworkChanged(manager); // Wi-Fi to Wi-Fi, say: the type did not change but the network did
                } else {
                    saveCertBlacklist(getFilesDir(), manager); // coming back from an outage ends certificate blacklistings
                }
                NodeRuntime r = runtime;
                if (r != null && nodes == manager && manager.current() == null) {
                    r.recoverNodes();
                }
            }

            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                // Validated: Android's own internet check passed, so this is no captive portal. Until it is, a
                // certificate failure is only an ordinary strike (NodeManager.setNetworkValidated).
                manager.setNetworkValidated(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                int now = (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? 1 : 0)
                        | (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? 2 : 0)
                        | (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? 4 : 0);
                int before = transports.getAndSet(now);
                if (now == before) {
                    return;
                }
                if (now == 0) {
                    if (before != -1) {
                        // The tunnel network outlives the real one, so onLost never fires: no node can be
                        // blamed for an outage (airplane mode would otherwise blacklist every node).
                        Log.i(TAG, "network lost");
                        manager.setOnline(false);
                    }
                    return;
                }
                if (before == -1) {
                    return;
                }
                Log.i(TAG, "network type changed: " + before + " -> " + now);
                if (before == 0) {
                    manager.setOnline(true); // clears the failures counted around the outage
                }
                certificateNetworkChanged(manager);
                NodeRuntime r = runtime;
                if (r != null && nodes == manager) {
                    if (manager.current() == null) {
                        r.recoverNodes();
                    } else {
                        r.scheduleNetworkRetest();
                    }
                }
            }

            @Override
            public void onLost(Network n) {
                if (last.compareAndSet(n, null)) { // a replacement network has already reported itself
                    manager.setOnline(false);
                }
            }
        };
        cm.registerDefaultNetworkCallback(cb);
        networkCallback = cb;
    }

    private synchronized void unwatchNetwork() {
        if (networkCallback != null) {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm != null) {
                try {
                    cm.unregisterNetworkCallback(networkCallback);
                } catch (IllegalArgumentException e) {
                    // already unregistered
                }
            }
            networkCallback = null;
        }
    }

    private final Object lastNodeLock = new Object();
    private Node lastNode; // the node that carried traffic before this change; null at a fresh start
    private boolean lastPinned;

    private void onCurrentNodeChanged(Node node) {
        NodeManager m = nodes;
        Log.i(TAG, "current node changed: " + (node == null ? "none" : "ok") + (m == null ? "" : ", " + m.summary()));
        if (node != null) {
            // Tell the user when an unpinned node died and another took over. A pin, an unpin and a
            // dead pinned node are the user's doing or have their own notice.
            boolean pinnedNow = m != null && m.pinnedKey() != null;
            synchronized (lastNodeLock) {
                if (lastNode != null && !pinnedNow && !lastPinned
                        && !NodeManager.keyOf(lastNode).equals(NodeManager.keyOf(node))) {
                    if (!quietSwitch) {
                        boolean oldWorking = false;
                        if (m != null) {
                            String oldKey = NodeManager.keyOf(lastNode);
                            for (NodeInfo n : m.snapshot()) {
                                if (NodeManager.keyOf(n.node).equals(oldKey)) {
                                    oldWorking = n.state == NodeInfo.State.WORKING;
                                }
                            }
                        }
                        notice.compareAndSet(null, oldWorking
                                ? getString(R.string.vpn_notice_node_faster, node.name, lastNode.name)
                                : getString(R.string.vpn_notice_node_switched, node.name, lastNode.name));
                    }
                }
                lastNode = node;
                lastPinned = pinnedNow;
            }
        }
        recordNode(node);
        applyIpv6();
        if (m != null && m.currentIpv6Unknown()) {
            probeIpv6();
        }
        NodeRuntime r = runtime;
        if (node == null && r != null) {
            r.recoverNodes(); // nothing usable: look for a node now, and keep looking
        }
    }

    /** IPv6 is allowed only while the current node is known to have IPv6 egress; otherwise apps get IPv4 only. */
    private void applyIpv6() {
        NodeManager m = nodes;
        boolean allow = m != null && m.currentHasIpv6();
        Socks5Bridge b = bridge;
        DNSResolver r = dnsResolver;
        if (b != null) {
            b.setAllowIPv6(allow);
        }
        if (r != null) {
            r.setAllowIPv6(allow);
        }
        Log.i(TAG, "ipv6 " + (allow ? "on" : "off"));
    }

    /**
     * Checks the current node for IPv6 egress on a thread of its own: a node without it makes the
     * probe wait for a connection to be closed or time out.
     */
    private void probeIpv6() {
        NodeManager m = nodes;
        NodeTester t = nodeTester;
        Node node = m == null ? null : m.current();
        if (node == null || t == null) {
            return;
        }
        Thread th = new Thread(() -> {
            boolean has = t.hasIpv6(node);
            if (nodes == m) { // not stopped or restarted meanwhile
                m.setIpv6(node, has);
                applyIpv6();
            }
        }, "ipv6-probe");
        th.setDaemon(true);
        th.start();
    }

    /** Every node with its state, best first, for the Node list screen. Empty while the tunnel is down. */
    static List<NodeInfo> nodeStatus() {
        Filt3rVpnService s = instance;
        NodeManager m = s == null ? null : s.nodes;
        return m == null ? Collections.emptyList() : m.snapshot();
    }

    /** The full node scan's progress, or null while the tunnel is down. */
    static NodeManager.ScanStatus scanStatus() {
        Filt3rVpnService s = instance;
        NodeManager m = s == null ? null : s.nodes;
        return m == null ? null : m.scanStatus();
    }

    /** When the last node test round finished (wall-clock ms), or 0 if none has or the tunnel is down. */
    static long lastNodeTestMs() {
        Filt3rVpnService s = instance;
        NodeManager m = s == null ? null : s.nodes;
        return m == null ? 0 : m.lastRoundMs();
    }

    /**
     * Re-tests the best nodes and a random sample now, and re-checks the current node's IPv6. Runs
     * on the maintenance thread; {@code done} is called there when it ends (post to the main thread
     * before touching views).
     *
     * @return false if the tunnel is not running or a re-test is already under way
     */
    static boolean retestNodes(Runnable done) {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        ScheduledExecutorService maint = s == null ? null : s.maintenance;
        if (r == null || maint == null || !r.retesting.compareAndSet(false, true)) {
            return false;
        }
        try {
            maint.execute(() -> {
                try {
                    r.testRound(ROUND_TOP, START_ROUND_NODES);
                    r.speedRound(ROUND_TOP);
                    r.ipv6Round();
                    s.applyIpv6();
                    s.probeIpv6();
                } finally {
                    r.retesting.set(false);
                    done.run();
                }
            });
        } catch (RejectedExecutionException e) { // the tunnel was stopped just now
            r.retesting.set(false);
            return false;
        }
        return true;
    }

    /**
     * Downloads subscriptions now through the node, whatever their interval. {@code slot} -1: every
     * subscription the tunnel started with; 0-2: that slot as saved in Settings now (also if it was
     * changed or switched off since the start; its nodes join the running list only if the tunnel
     * started with the same address). {@code done} gets true if every download worked; it runs on a
     * background thread (post to the main thread before touching views) and always runs once started.
     *
     * @return false if the tunnel is not running, the slot is empty, there is no subscription, or an update is already under way
     */
    static boolean updateSubscriptionsNow(int slot, Consumer<Boolean> done) {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        if (r == null) {
            return false;
        }
        Settings.Subscription target = null;
        if (slot >= 0) {
            for (Settings.Subscription sub : new Settings(s).subscriptions()) {
                if (sub.slot == slot) {
                    target = sub;
                }
            }
            if (target == null) {
                return false;
            }
        } else if (!r.store.hasSubscriptions()) {
            return false;
        }
        if (!r.updating.compareAndSet(false, true)) {
            return false;
        }
        Settings.Subscription one = target;
        // Not on the maintenance or refresher pool: stopEverything shuts those down and would drop
        // the task, leaving the caller's spinner stuck. Here its fetcher.cancel() ends the download.
        Thread t = new Thread(() -> {
            boolean ok = false;
            try {
                ok = r.downloadNow(one);
            } finally {
                try {
                    done.accept(ok);
                } finally {
                    r.updating.set(false);
                }
            }
        }, "subscription-update");
        t.setDaemon(true);
        t.start();
        return true;
    }

    /**
     * Re-tests one node (latency, speed and IPv6 if it answers). Like {@link #retestNodes}, {@code done}
     * runs on the maintenance thread.
     *
     * @return false if the tunnel is not running or a re-test is already under way
     */
    static boolean retestNode(Node node, Runnable done) {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        ScheduledExecutorService maint = s == null ? null : s.maintenance;
        if (r == null || maint == null || !r.retesting.compareAndSet(false, true)) {
            return false;
        }
        try {
            maint.execute(() -> {
                try {
                    List<Node> one = List.of(node);
                    r.tester.testAndRecord(r.manager, one, 1);
                    for (NodeInfo n : r.manager.snapshot()) {
                        if (NodeManager.keyOf(n.node).equals(NodeManager.keyOf(node))
                                && n.state == NodeInfo.State.WORKING) {
                            r.tester.speedAndRecord(r.manager, one);
                            r.tester.ipv6AndRecord(r.manager, one, 1);
                        }
                    }
                } finally {
                    r.retesting.set(false);
                    done.run();
                }
            });
        } catch (RejectedExecutionException e) { // the tunnel was stopped just now
            r.retesting.set(false);
            return false;
        }
        return true;
    }

    /**
     * Re-reads every saved node into the running list (after a pasted node was added or removed) and,
     * for an added node, tests it. Does nothing while the tunnel is down: the next start loads the file.
     */
    static void reloadNodes(Node added) {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        ScheduledExecutorService maint = s == null ? null : s.maintenance;
        if (r == null || maint == null) {
            return;
        }
        try {
            maint.execute(() -> r.manager.setNodes(r.store.load()));
        } catch (RejectedExecutionException e) { // the tunnel was stopped just now
            return;
        }
        if (added != null) {
            retestNode(added, () -> { });
        }
    }

    /**
     * Pins a node chosen in the Node list; a node that was never tested is tested first. Runs on
     * the maintenance thread, and {@code done} is called there (post to the main thread before
     * touching views). If the node does not answer, nothing is pinned and {@link #takeNotice} says so.
     *
     * @return false if the tunnel is not running
     */
    static boolean pinNode(Node node, Runnable done) {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        ScheduledExecutorService maint = s == null ? null : s.maintenance;
        if (r == null || maint == null) {
            return false;
        }
        try {
            maint.execute(() -> {
                try {
                    if (!r.manager.pin(node)) { // not tested yet
                        try {
                            r.manager.recordTest(node, r.tester.test(node));
                        } catch (IOException | RuntimeException e) {
                            r.manager.recordFailure(node, "pin test failed, " + e.getClass().getSimpleName(), e);
                            notice.set(s.getString(R.string.vpn_notice_node_no_answer, node.name));
                            return;
                        }
                        if (!r.manager.pin(node)) {
                            return;
                        }
                    }
                    new Settings(s).setPinnedNode(NodeManager.keyOf(node));
                } finally {
                    done.run();
                }
            });
        } catch (RejectedExecutionException e) { // the tunnel was stopped just now
            return false;
        }
        return true;
    }

    /** Removes the pin; the current node keeps carrying traffic until it dies. */
    static void unpinNode() {
        Filt3rVpnService s = instance;
        NodeManager m = s == null ? null : s.nodes;
        if (m != null) {
            m.unpin();
        }
        if (s != null) {
            new Settings(s).setPinnedNode(null);
        }
    }

    /** A one-time message for the user (a pinned node died, or a pin attempt failed), or null. */
    static String takeNotice() {
        return notice.getAndSet(null);
    }

    /** True once after a start failed because the bootstrap resolver could not be reached (no network at the first connect). */
    static boolean takeResolverFailure() {
        return resolverFailed.getAndSet(false);
    }

    /** One line for Settings about the IP blocklist: empty when it is off or the tunnel is down. */
    static String ipBlockStatus() {
        return ipBlockStatus;
    }

    /** DNS that apps sent around the filter since this connect, as {plain TCP 53, DNS-over-TLS}; null while the tunnel is down. */
    static long[] dnsBypassCounts() {
        Filt3rVpnService s = instance;
        Socks5Bridge b = s == null ? null : s.bridge;
        return b == null ? null : new long[] {b.dnsBypassTcp(), b.dnsBypassTls()};
    }

    /** Connections to local addresses that reached the tunnel since this connect; -1 while the tunnel is down. */
    static long localConnections() {
        Filt3rVpnService s = instance;
        Socks5Bridge b = s == null ? null : s.bridge;
        return b == null ? -1 : b.localConnections();
    }

    /**
     * Starts a filter-list download now (the filter does it on its own thread).
     *
     * @return false if the tunnel is not running, so there is no node to download through
     */
    static boolean updateFilters() {
        Filt3rVpnService service = instance;
        if (service == null || TunnelState.get() != TunnelState.State.RUNNING) {
            return false;
        }
        DNSFilterManager.getInstance().triggerUpdateFilter();
        service.refreshIpBlockNow();
        return true;
    }

    /** What the hourly maintenance needs; created once the tunnel is up. */
    private final class NodeRuntime {
        final NodeManager manager;
        final NodeTester tester;
        final NodeStore store;
        final FailoverDialer viaNode;
        final AtomicBoolean retesting = new AtomicBoolean();
        /** One fetcher for the subscription and resolver-list downloads, so stopEverything can cut them off. */
        final HttpsFetcher fetcher;
        final AtomicBoolean updating = new AtomicBoolean();
        final AtomicBoolean recovering = new AtomicBoolean();
        /** The start round, still running when the tunnel came up; the settle step waits for it. */
        volatile NodeTester.Round startRound;
        private ScheduledFuture<?> netRetest; // guarded by this
        /** Looks names up through the node with the built-in resolver, so a bad user choice cannot block downloads. */
        final UpstreamNameResolver names;

        NodeRuntime(NodeManager manager, NodeTester tester, NodeStore store,
                    FailoverDialer viaNode, DnsCryptStamp testStamp) {
            this.manager = manager;
            this.tester = tester;
            this.store = store;
            this.viaNode = viaNode;
            this.names = new UpstreamNameResolver(new DnsCryptUpstream(testStamp, viaNode));
            this.fetcher = new HttpsFetcher(viaNode, names);
        }

        /** Downloads {@code one} now, or every subscription of this start if null, and reloads the running list. @return true if every download worked */
        boolean downloadNow(Settings.Subscription one) {
            try {
                if (one == null) {
                    store.update(fetcher, names, false);
                } else {
                    store.updateOne(one, fetcher, names);
                }
                if (one == null || store.supplies(one)) { // another address joins only after a restart
                    manager.setNodesAfterUpdate(store.load());
                    saveCertBlacklist(getFilesDir(), manager); // an update clears the permanent blacklisting
                    Log.i(TAG, "subscriptions updated: " + manager.summary());
                }
            } catch (IOException | RuntimeException e) { // a hostile server must fail the update, never end the process
                Log.w(TAG, "subscription update failed: " + e.getMessage());
                return false;
            }
            return one != null || !store.anyFailed();
        }

        /** Re-reads the subscriptions through the node when a subscription is due. */
        void updateSubscriptions() {
            if (!store.anyDue()) {
                return;
            }
            try {
                store.update(fetcher, names, true);
                manager.setNodesAfterUpdate(store.load());
                saveCertBlacklist(getFilesDir(), manager);
                Log.i(TAG, "subscriptions updated: " + manager.summary());
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "subscription update failed: " + e.getMessage());
            }
        }

        /**
         * Downloads the official resolver list, checks its signature, tests every DNSCrypt and DoH resolver in
         * it through the node and keeps the ones that answer.
         *
         * @param force false to skip when the stored list is younger than a week
         */
        void refreshResolvers(boolean force) {
            ResolverStore resolvers = new ResolverStore(getFilesDir());
            if (!force && !resolvers.isOlderThan(RESOLVER_LIST_MAX_AGE_MS)) {
                return;
            }
            try {
                String list = fetcher.get(RESOLVER_LIST_URL);
                String signature = fetcher.get(RESOLVER_LIST_URL + ".minisig");
                if (!MinisignVerifier.verify(list.getBytes(StandardCharsets.UTF_8), signature, RESOLVER_LIST_KEY)) {
                    throw new IOException("resolver list signature is not valid");
                }
                List<ResolverTester.Result> working = ResolverTester.testAll(
                        ResolverList.parse(list), viaNode, names, TEST_THREADS, RESOLVER_TEST_TIMEOUT_S);
                if (working.isEmpty()) {
                    throw new IOException("no resolver answered");
                }
                resolvers.save(working);
                Log.i(TAG, "resolver list updated: " + working.size() + " working");
            } catch (IOException e) {
                Log.w(TAG, "resolver list update failed: " + e.getMessage());
            }
        }

        /**
         * Looks for a working node until there is one: tests at once, then again after 30 s,
         * doubling up to 10 minutes. Nothing is tested while the device has no network (the
         * manager is told by the network callback). Does nothing if a search is already under way.
         */
        void recoverNodes() {
            ScheduledExecutorService maint = maintenance;
            if (maint == null || !recovering.compareAndSet(false, true)) {
                return;
            }
            try {
                maint.execute(() -> recoveryStep(maint, RECOVERY_FIRST_S));
            } catch (RejectedExecutionException e) { // the tunnel was stopped just now
                recovering.set(false);
            }
        }

        private void recoveryStep(ScheduledExecutorService maint, long nextDelayS) {
            boolean again = false;
            try {
                if (manager.current() == null) {
                    if (manager.isOnline()) {
                        testRound(0, START_ROUND_NODES);
                    }
                    again = manager.current() == null;
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "node search failed: " + e);
                again = manager.current() == null;
            } finally {
                if (again) {
                    try {
                        maint.schedule(() -> recoveryStep(maint, Math.min(nextDelayS * 2, RECOVERY_MAX_S)),
                                nextDelayS, TimeUnit.SECONDS);
                    } catch (RejectedExecutionException e) { // stopped
                        recovering.set(false);
                    }
                } else {
                    recovering.set(false);
                }
            }
        }

        /**
         * Tests the fast nodes first, then the best-ranked {@code top} nodes and the {@code explore}
         * least recently tested others (fast nodes go first because a round drops tests still queued
         * at its time cap). The current node stays unless it died.
         */
        void testRound(int top, int explore) {
            List<Node> pick = new ArrayList<>(manager.fastNodes(FAST_RETEST_MAX));
            for (Node n : manager.pickForTest(top, explore, RANDOM)) {
                if (!pick.contains(n)) {
                    pick.add(n);
                }
            }
            tester.testAndRecord(manager, pick, TEST_THREADS);
            Log.i(TAG, "node round: " + manager.summary());
            saveRanks();
        }

        /** One step of the full node scan, on the sweeper thread. */
        void sweepStep() {
            if (!manager.isOnline() || manager.current() == null) {
                return;
            }
            if (new Settings(Filt3rVpnService.this).testOnlyWhenCheap() && !cheapToTest()) {
                return;
            }
            if (!manager.sweeping()) {
                if (!manager.sweepDue(SWEEP_REPEAT_MS)) {
                    return;
                }
                manager.startSweep();
                Log.i(TAG, "full scan started: " + manager.summary());
            }
            List<Node> batch = manager.nextSweepBatch(SWEEP_WINDOW_MS,
                    TimeUnit.SECONDS.toMillis(SWEEP_STEP_S), SWEEP_MAX_BATCH, RANDOM);
            if (!batch.isEmpty()) {
                tester.testAndRecord(manager, batch, SWEEP_THREADS);
                return;
            }
            manager.finishSweep();
            Log.i(TAG, "full scan done: " + manager.summary());
            if (manager.currentIsSlow()) {
                List<Node> fast = manager.fastNodes(SLOW_SWITCH_CHECK);
                if (!fast.isEmpty()) {
                    tester.testAndRecord(manager, fast, SLOW_SWITCH_CHECK);
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    if (manager.switchIfSlow(2, SLOW_SWITCH_GAIN_MS)) {
                        Log.i(TAG, "left a slow node: " + manager.summary());
                    }
                }
            }
            saveRanks();
        }

        private final Object ranksLock = new Object();

        /**
         * Writes the best and the fast nodes' samples to the ranking file, so the next start begins with them.
         * Locked: the maintenance and scan threads both save, and the file is written through one temp file.
         */
        void saveRanks() {
            synchronized (ranksLock) {
                try {
                    NodeRankFile.write(new File(getFilesDir(), RANKS_FILE), System.currentTimeMillis(),
                            manager.exportRanks(RANKS_MIN, RANKS_MAX));
                } catch (IOException e) {
                    Log.w(TAG, "rank save failed: " + e);
                }
            }
        }

        /**
         * Runs once on the maintenance thread after a start: lets the start round finish, re-tests the
         * best few nodes and quietly moves to a clearly faster one.
         */
        void settleAfterStart() {
            NodeTester.Round r = startRound;
            if (r == null) {
                return;
            }
            startRound = null;
            r.awaitDone();
            if (Thread.currentThread().isInterrupted()) {
                return; // the tunnel was stopped
            }
            tester.testAndRecord(manager, manager.pickForTest(SETTLE_TOP, 0, RANDOM), SETTLE_TOP);
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            quietSwitch = true;
            try {
                manager.switchIfFaster(1.3, 50, 2);
            } finally {
                quietSwitch = false;
            }
            saveRanks();
            Log.i(TAG, "settle: " + manager.summary());
        }

        /** Opt-in: moves to a node at least twice as fast and 100 ms quicker (never leaves a pin). */
        void maybeSwitchFaster() {
            if (Thread.currentThread().isInterrupted()) {
                return; // the tunnel was stopped
            }
            if (new Settings(Filt3rVpnService.this).switchToFaster() && manager.switchIfFaster(2.0, 100, 3)) {
                Log.i(TAG, "switched to a faster node: " + manager.summary());
            }
        }

        /** Re-tests the nodes shortly after the device changed network; a new change replaces a pending one. */
        synchronized void scheduleNetworkRetest() {
            ScheduledExecutorService maint = maintenance;
            if (maint == null) {
                return;
            }
            if (netRetest != null) {
                netRetest.cancel(false);
            }
            try {
                netRetest = maint.schedule(this::networkRetest, NET_RETEST_DELAY_S, TimeUnit.SECONDS);
            } catch (RejectedExecutionException e) { // the tunnel was stopped just now
                netRetest = null;
            }
        }

        private void networkRetest() {
            try {
                if (new Settings(Filt3rVpnService.this).testOnlyWhenCheap() && !cheapToTest()) {
                    Log.i(TAG, "network re-test skipped: metered network and not charging");
                    return;
                }
                if (manager.current() == null) {
                    return; // recovery owns that case
                }
                testRound(ROUND_TOP, ROUND_EXPLORE);
                maybeSwitchFaster();
            } catch (RuntimeException | Error e) {
                Log.w(TAG, "network re-test failed: " + e);
            }
        }

        /** Probes every working node for IPv6 egress, so the Node list can show it on every row. */
        void ipv6Round() {
            List<Node> working = new ArrayList<>();
            for (NodeInfo n : manager.snapshot()) {
                if (n.state == NodeInfo.State.WORKING) {
                    working.add(n.node);
                }
            }
            tester.ipv6AndRecord(manager, working, TEST_THREADS);
            Log.i(TAG, "ipv6 round: " + working.size() + " nodes");
        }

        /** Speed-tests the best-ranked working nodes, one at a time. */
        void speedRound(int top) {
            List<Node> best = new ArrayList<>();
            for (NodeInfo n : manager.snapshot()) {
                if (n.state == NodeInfo.State.WORKING && best.size() < top) {
                    best.add(n.node);
                }
            }
            tester.speedAndRecord(manager, best);
            Log.i(TAG, "speed round: " + best.size() + " nodes");
        }
    }

    private void startMaintenance(NodeManager manager, NodeTester tester, NodeStore store,
                                  FailoverDialer viaNode, DnsCryptStamp testStamp, NodeTester.Round startRound) {
        NodeRuntime r = new NodeRuntime(manager, tester, store, viaNode, testStamp);
        r.startRound = startRound;
        runtime = r;
        ScheduledExecutorService maint = Executors.newSingleThreadScheduledExecutor();
        maintenance = maint;
        maint.execute(() -> {
            try {
                r.settleAfterStart();
            } catch (RuntimeException | Error e) {
                Log.w(TAG, "settle failed: " + e);
            }
        });
        // Downloads run on their own thread: a slow server must not hold up node tests and failover.
        ScheduledExecutorService ref = Executors.newSingleThreadScheduledExecutor();
        refresher = ref;
        maint.scheduleWithFixedDelay(() -> {
            try {
                if (new Settings(this).testOnlyWhenCheap() && !cheapToTest()) {
                    Log.i(TAG, "node round skipped: metered network and not charging");
                    return;
                }
                r.testRound(ROUND_TOP, ROUND_EXPLORE);
                r.maybeSwitchFaster();
                probeIpv6();
            } catch (RuntimeException | Error e) {
                Log.w(TAG, "maintenance failed: " + e);
            }
        }, FIRST_MAINTENANCE_MIN, MAINTENANCE_MIN, TimeUnit.MINUTES);
        ref.scheduleWithFixedDelay(() -> {
            try {
                r.updateSubscriptions();
                r.refreshResolvers(false);
            } catch (RuntimeException | Error e) {
                Log.w(TAG, "refresh failed: " + e);
            }
        }, FIRST_MAINTENANCE_MIN, MAINTENANCE_MIN, TimeUnit.MINUTES);
        ScheduledExecutorService sweep = Executors.newSingleThreadScheduledExecutor();
        scope.adopt(sweep::shutdownNow);
        sweep.scheduleWithFixedDelay(() -> {
            try {
                r.sweepStep();
            } catch (RuntimeException | Error e) {
                Log.w(TAG, "full scan step failed: " + e);
            }
        }, SWEEP_FIRST_S, SWEEP_STEP_S, TimeUnit.SECONDS);
    }

    /**
     * Keeps the router and other local devices out of the tunnel. 10.0.0.0/8 holds our own DNS
     * address, so that one address gets its own route back in: the longer prefix wins.
     */
    private static void bypassLocalNetworks(Builder builder) {
        exclude(builder, "10.0.0.0", 8);
        exclude(builder, "172.16.0.0", 12);
        exclude(builder, "192.168.0.0", 16);
        exclude(builder, "169.254.0.0", 16);
        exclude(builder, "fc00::", 7);
        exclude(builder, "fe80::", 10);
        builder.addRoute(DNS_V4, 32);
    }

    private static void exclude(Builder builder, String address, int prefixLength) {
        try {
            builder.excludeRoute(new IpPrefix(InetAddress.getByName(address), prefixLength));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // a fixed IP literal: no lookup happens
        }
    }

    /** True on an unmetered network (normally Wi-Fi) or while charging: the hourly node tests cost data and battery. */
    private boolean cheapToTest() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        Network active = cm == null ? null : cm.getActiveNetwork();
        NetworkCapabilities caps = active == null ? null : cm.getNetworkCapabilities(active);
        if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            return true;
        }
        BatteryManager battery = getSystemService(BatteryManager.class);
        return battery != null && battery.isCharging();
    }

    /**
     * Loads the IP blocklist on the refresher thread: from its cache file if that is fresh, else
     * through the node. A failure only means the tunnel runs without it. Later it checks every
     * maintenance period whether the cache is older than the refresh interval. Call under
     * {@code lock} after {@link #startMaintenance}, which creates the refresher.
     */
    private void startIpBlock(StartScope scope, HttpsFetcher fetcher, long maxAgeMs) {
        File cache = new File(getFilesDir(), "ipblock.txt");
        refresher.execute(() -> loadIpBlock(scope, fetcher, maxAgeMs));
        refresher.scheduleWithFixedDelay(() -> {
            if (System.currentTimeMillis() - cache.lastModified() >= maxAgeMs) {
                loadIpBlock(scope, fetcher, maxAgeMs);
            }
        }, MAINTENANCE_MIN, MAINTENANCE_MIN, TimeUnit.MINUTES);
    }

    /** "Update lists now": downloads the IP blocklist again, if it is on and the tunnel is up. */
    private void refreshIpBlockNow() {
        HttpsFetcher fetcher = filterFetcher;
        ScheduledExecutorService ref = refresher;
        if (fetcher == null || ref == null || ipBlockStatus.isEmpty()) { // empty: the IP list is off in this run
            return;
        }
        StartScope current = scope;
        ipBlockStatus = getString(R.string.vpn_ip_block_updating);
        try {
            ref.execute(() -> loadIpBlock(current, fetcher, 0));
        } catch (RejectedExecutionException e) {
            // the tunnel is stopping
        }
    }

    /** The IP blocklist is used by the DNS answers and by the bridge's connections; they are always set together. */
    private static void applyIpBlock(Socks5Bridge b, IpBlockList list) {
        if (b != null) {
            b.setIpBlockList(list);
        }
        DNSResponsePatcher.setIpBlockList(list);
    }

    /** Runs on the refresher thread. maxAgeMs 0 forces a download. */
    private void loadIpBlock(StartScope scope, HttpsFetcher fetcher, long maxAgeMs) {
        File cache = new File(getFilesDir(), "ipblock.txt");
        IpBlockList own = LocalLists.loadIpLists(this); // lists the user picked from files; may be null
        IpBlockList list = null;
        String failure = null;
        try {
            list = IpBlockList.refresh(cache, IpBlockList.DEFAULT_URL, fetcher::stream, maxAgeMs);
        } catch (IOException | RuntimeException | Error e) {
            failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Log.w(TAG, "IP blocklist not loaded: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (list != null && own != null) {
            list = list.plus(own);
        } else if (list == null) {
            list = own; // the download failed: the user's own lists still apply
        }
        if (list != null) {
            synchronized (lock) {
                if (scope.isClosed()) {
                    return; // stopped or restarted meanwhile: this list belongs to a bridge that is gone
                }
                applyIpBlock(bridge, list);
            }
            Log.i(TAG, "IP blocklist loaded: " + list.size() + " entries");
        }
        if (failure == null) {
            ipBlockStatus = getString(R.string.vpn_ip_block_loaded, list.size());
        } else {
            ipBlockStatus = getString(R.string.vpn_ip_block_not_loaded_status, failure);
            notice.set(getString(R.string.vpn_notice_ip_block_not_loaded, failure));
        }
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screenOff);
        worker.shutdownNow();
        stopEverything();
        if (TunnelState.get() != TunnelState.State.FAILED) {
            TunnelState.set(TunnelState.State.STOPPED);
        }
        instance = null;
        TunnelState.unregister(widgetListener);
        // The listener's last callback is posted to the main thread and would arrive after the
        // unregister above, so refresh once directly with the final state.
        Filt3rWidget.refresh(this);
        Shortcuts.publish(this);
    }

    @Override
    public void onRevoke() {
        new Settings(this).setWantsRunning(false); // another VPN app took over on purpose: do not take it back at boot
        shutdown(TunnelState.State.STOPPED);
    }

    private void shutdown(TunnelState.State finalState) {
        stopEverything();
        TunnelState.set(finalState);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /**
     * A restart failed while the old interface is still held and the user chose to block traffic
     * when no node works: keep the interface (nobody reads it, so traffic is dropped), show that in
     * the notification and the app, and leave the way out to Connect or Stop.
     */
    private void blockAfterFailedRestart() {
        stopEverything(true);
        TunnelState.set(TunnelState.State.FAILED);
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                buildNotification(getString(R.string.vpn_notification_restart_failed_title),
                        getString(R.string.vpn_notification_restart_failed_text)));
    }

    private Notification buildNotification() {
        long until = TunnelState.pausedUntil();
        if (until == 0) {
            return buildNotification(getString(R.string.vpn_notification_running_title),
                    getString(R.string.vpn_notification_running_text));
        }
        return buildNotification(getString(R.string.vpn_notification_paused_title),
                getString(R.string.vpn_notification_paused_text,
                        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(new java.util.Date(until))));
    }

    /**
     * Lets everything through for {@code minutes} (0 = filtering back on). The filter itself checks the
     * deadline on every query, so the timer here only refreshes the screen and the notification.
     */
    private void setPause(int minutes) {
        handler.removeCallbacks(resumeTask);
        long until = minutes > 0 ? System.currentTimeMillis() + minutes * 60_000L : 0;
        DNSResponsePatcher.setPausedUntil(until);
        TunnelState.setPausedUntil(until);
        if (until != 0) {
            handler.postDelayed(resumeTask, minutes * 60_000L);
        }
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
    }

    private final Runnable resumeTask = () -> {
        if (TunnelState.get() == TunnelState.State.RUNNING) {
            setPause(0);
        }
    };

    private Notification buildNotification(String title, String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, Filt3rVpnService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        boolean paused = TunnelState.pausedUntil() != 0;
        PendingIntent pause = PendingIntent.getService(this, 2,
                new Intent(this, Filt3rVpnService.class)
                        .setAction(paused ? ACTION_RESUME : ACTION_PAUSE)
                        .putExtra(EXTRA_MINUTES, NOTIFICATION_PAUSE_MINUTES),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                        getString(R.string.vpn_notification_action_stop), stop)
                        .setAuthenticationRequired(true) // not usable from the lock screen
                        .build());
        if (TunnelState.get() == TunnelState.State.RUNNING) {
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    paused ? getString(R.string.vpn_notification_action_resume)
                            : getString(R.string.vpn_notification_action_pause, NOTIFICATION_PAUSE_MINUTES), pause)
                    .setAuthenticationRequired(true)
                    .build());
        }
        return b.build();
    }

    /**
     * Tests a resolver stamp through the current node, for the Settings screen's custom-stamp field.
     * Blocks; call it off the main thread.
     *
     * @return a short result such as "works, 340 ms"
     * @throws IOException with a reason a user can read
     */
    static String checkResolver(Context ctx, String stampText) throws IOException {
        ResolverStamp stamp;
        try {
            stamp = ResolverStamp.parse(stampText);
        } catch (IllegalArgumentException e) {
            throw new IOException(ctx.getString(R.string.vpn_check_bad_stamp, e.getMessage()));
        }
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        if (r == null) {
            throw new IOException(ctx.getString(R.string.vpn_check_start_vpn_first));
        }
        try {
            return ctx.getString(R.string.vpn_check_works, ResolverTester.test(stamp, r.viaNode, r.names));
        } catch (IOException e) {
            throw new IOException(ctx.getString(R.string.vpn_check_no_answer, e.getMessage()));
        } catch (RuntimeException e) { // a hostile DoH server must not end the process; its text is not shown
            throw new IOException(ctx.getString(R.string.vpn_check_no_answer, e.getClass().getSimpleName()));
        }
    }

    /** Session traffic through the tunnel as {up, down} bytes since the last reset, or null while the tunnel is down. */
    static long[] trafficBytes() {
        long[] raw = rawTraffic();
        return raw == null ? null : new long[] {Math.max(0, raw[0] - baseUp), Math.max(0, raw[1] - baseDown)};
    }

    private static long[] rawTraffic() {
        Filt3rVpnService s = instance;
        if (s == null || s.bridge == null) {
            return null;
        }
        long[] hev = TProxyService.TProxyGetStats();
        return hev != null && hev.length >= 4 ? new long[] {hev[1], hev[3]} : null;
    }

    /** The DNS resolver in use as {name, ip}, or null while the tunnel is down. */
    static String[] resolver() {
        return resolverInfo;
    }

    /** DNS decisions this session as {blocked, allowed}. */
    static long[] dnsCounts() {
        return new long[] {dnsBlocked.get(), dnsAllowed.get()};
    }

    /** Starts the traffic and DNS counters and the peak speed again from zero (the graph stays). */
    static void resetCounters() {
        long[] raw = rawTraffic();
        if (raw != null) {
            baseUp = raw[0];
            baseDown = raw[1];
        }
        dnsBlocked.set(0);
        dnsAllowed.set(0);
        TrafficHistory.resetPeak(System.currentTimeMillis());
    }

    /**
     * Looks an IP up through the node ({@code ip} null asks for the address the world sees). Blocks
     * on the network: call it from a thread of your own.
     *
     * @throws IOException if the tunnel is down or both providers failed
     */
    static IpLookup.Result lookupIp(String ip) throws IOException {
        Filt3rVpnService s = instance;
        NodeRuntime r = s == null ? null : s.runtime;
        if (r == null) {
            throw new IOException("not connected");
        }
        return IpLookup.lookup(r.fetcher::get, ip);
    }

    /** What the firewall says about this app's traffic. While a rule exists, a flow with no known owner is refused (ADR 0008). */
    private Verdict firewallVerdict(AppId owner) {
        return firewall.decide(owner == null ? null : owner.key());
    }

    /**
     * Reads the firewall rules from settings. Call after any change; the next flow uses the new rules. The one rule
     * change that needs more is the first box on an Exempt app (or the last one cleared): that app has to enter (or
     * leave) the tunnel, so the tunnel is re-established, once.
     */
    static void reloadFirewall() {
        Filt3rVpnService s = instance;
        if (s != null) {
            Settings settings = new Settings(s);
            s.loadFirewall(settings);
            s.recheckOpenFlows();
            s.restartIfExemptSetChanged(settings);
        }
    }

    private void restartIfExemptSetChanged(Settings settings) {
        if (tun == null || starting || restartQueued) {
            return; // not running; or a start is on (it checks again when it ends); or a restart is already coming
        }
        Set<String> now = ExemptTunnel.outside(exemptGroupMap(settings.exemptApps()), settings.appRules());
        if (!now.equals(tunnelOutside)) {
            restartQueued = true;
            startForegroundService(new Intent(this, Filt3rVpnService.class).setAction(ACTION_RESTART));
        }
    }

    /** Closes the open connections the firewall now refuses. Runs on the owner thread: it asks Android who owns each one. */
    private void recheckOpenFlows() {
        Socks5Bridge b = bridge;
        if (b != null) {
            ownerLookups.execute(b::recheckOpenConnections);
        }
    }

    private void loadFirewall(Settings settings) {
        firewall.configure(settings.appRules(), exemptGroupMap(settings.exemptApps()).values());
    }

    /** Each Exempt app with its user ID group: Android leaves the whole user ID out of the tunnel, so rules follow the group. */
    private Map<String, Set<String>> exemptGroupMap(Set<String> exemptPackages) {
        PackageManager pm = getPackageManager();
        Map<String, Set<String>> groups = new HashMap<>();
        for (String pkg : exemptPackages) {
            Set<String> group = new HashSet<>();
            group.add(pkg);
            try {
                String[] sharing = pm.getPackagesForUid(pm.getPackageUid(pkg, 0));
                if (sharing != null) {
                    Collections.addAll(group, sharing);
                }
            } catch (PackageManager.NameNotFoundException e) {
                // not installed any more: it still counts as itself
            }
            groups.put(pkg, group);
        }
        return groups;
    }

    /** One speed sample every few seconds while the tunnel runs; stopEverything cancels it with the other handler work. */
    private final Runnable sampleTick = new Runnable() {
        @Override
        public void run() {
            if (TunnelState.get() == TunnelState.State.RUNNING
                    && Effects.on(Filt3rVpnService.this, Effects.Effect.SPARKLINE)) {
                long[] raw = rawTraffic();
                if (raw != null) {
                    TrafficHistory.sample(raw[0], raw[1], System.currentTimeMillis());
                }
            }
            handler.postDelayed(this, TrafficHistory.INTERVAL_MS);
        }
    };

    /** Writes the node that just became current to the node history (only when the user switched it on). */
    private void recordNode(Node node) {
        if (node == null || !new Settings(this).historyEnabled()) {
            return;
        }
        String key = NodeManager.keyOf(node);
        boolean failover = false;
        synchronized (historyLock) {
            if (historyLastKey != null && !historyLastKey.equals(key)) {
                failover = true; // unless the node we left was fine: the user pinned another one
                NodeManager m = nodes;
                if (m != null) {
                    for (NodeInfo n : m.snapshot()) {
                        if (NodeManager.keyOf(n.node).equals(historyLastKey)) {
                            failover = n.state != NodeInfo.State.WORKING;
                        }
                    }
                }
            }
            historyLastKey = key;
        }
        NodeHistories.get(this).recordStart(key, failover);
    }

    private void recordNodeStop() {
        synchronized (historyLock) {
            historyLastKey = null;
        }
        NodeHistories.get(this).recordStop();
    }

    /** The node carrying traffic now, or null while the tunnel is down or no node is chosen. */
    static NodeInfo currentNode() {
        for (NodeInfo n : nodeStatus()) {
            if (n.current) {
                return n;
            }
        }
        return null;
    }

    /**
     * Writes hev's config (it holds the bridge credentials) to an owner-only file and deletes
     * it as soon as hev has read it. hev loads it on its own thread, so a FileObserver watches
     * for the close after reading; a timer is the backstop.
     */
    private void writeConfig() throws IOException {
        config = new File(getFilesDir(), "hev.yml");
        Files.deleteIfExists(config.toPath());
        Files.createFile(config.toPath(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        String yaml = "tunnel:\n"
                + "  mtu: " + MTU + "\n"
                + "  ipv4: 198.18.0.1\n"
                + "  ipv6: 'fc00::1'\n"
                + "socks5:\n"
                + "  port: " + bridge.getPort() + "\n"
                + "  address: 127.0.0.1\n"
                + "  udp: 'udp'\n"
                + "  username: '" + bridge.getUsername() + "'\n"
                + "  password: '" + bridge.getPassword() + "'\n"
                + "misc:\n"
                + "  log-level: warn\n";
        Files.write(config.toPath(), yaml.getBytes(StandardCharsets.UTF_8));

        final File file = config;
        final AtomicInteger opens = new AtomicInteger();
        configObserver = new FileObserver(file, FileObserver.OPEN | FileObserver.CLOSE_NOWRITE) {
            @Override
            public void onEvent(int event, String path) {
                if ((event & FileObserver.OPEN) != 0) {
                    opens.incrementAndGet();
                } else if ((event & FileObserver.CLOSE_NOWRITE) != 0) {
                    boolean deleted = file.delete();
                    Log.i(TAG, "config read by hev (opens=" + opens.get() + "), deleted=" + deleted);
                    stopWatching();
                }
            }
        };
        configObserver.startWatching();
        handler.postDelayed(this::deleteConfig, CONFIG_BACKSTOP_MS);
    }

    private void deleteConfig() {
        if (configObserver != null) {
            configObserver.stopWatching();
            configObserver = null;
        }
        if (config != null && config.exists()) {
            Log.w(TAG, "config still present, deleting (backstop), deleted=" + config.delete());
        }
    }

    private void startFilter() {
        FilterGate gate = new FilterGate();
        filterGate = gate;
        StartScope startScope = scope;
        FILTER_LIFE.execute(() -> {
            try {
                if (startScope.isClosed()) {
                    return; // stopped before it began: nothing to start
                }
                DNSFilterManager.getInstance().init();
                gate.ok = true;
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "filter init failed: " + e);
            } finally {
                gate.ready.countDown();
            }
        });
    }

    /** DNS waits here until the filter lists are loaded. A failed filter blocks DNS (fail closed). */
    private void awaitFilter() throws IOException {
        FilterGate gate = filterGate;
        try {
            if (!gate.ready.await(FILTER_WAIT_S, TimeUnit.SECONDS) || !gate.ok) {
                throw new IOException("filter not ready");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private void stopEverything() {
        stopEverything(false);
    }

    /**
     * Stops the tunnel and everything it owns. Takes the lock so that a start running on the worker
     * either handed its resources over before this (and they are closed here) or sees its scope
     * closed afterwards and discards them. The filter is stopped on its own thread, in order
     * with its init, because stopping can wait for a download.
     *
     * @param keepInterface true for a restart: the VPN interface stays open with nobody reading it
     *                      (traffic is dropped, not sent in the clear) until the new one replaces it
     */
    private void stopEverything(boolean keepInterface) {
        synchronized (lock) {
            scope.close(); // a start still running in the worker will notice and stop
            scope = new StartScope();
            unwatchNetwork();
            starting = false;
            ScheduledExecutorService m = maintenance;
            maintenance = null;
            if (m != null) {
                m.shutdownNow();
            }
            ScheduledExecutorService ref = refresher;
            refresher = null;
            if (ref != null) {
                ref.shutdownNow();
            }
            NodeRuntime r = runtime;
            if (r != null) {
                r.fetcher.cancel();
                NodeTester.Round sr = r.startRound;
                if (sr != null) {
                    sr.cancel();
                }
            }
            NodeTester.Round search = searchRound;
            searchRound = null;
            if (search != null) {
                search.cancel(); // frees the worker thread that waits for it
            }
            HttpsFetcher first = bootstrapFetcher;
            bootstrapFetcher = null;
            if (first != null) {
                first.cancel();
            }
            HttpsFetcher lists = filterFetcher;
            filterFetcher = null;
            if (lists != null) {
                DNSFilterManager.requestAbort(); // first: the cut below must read as an abort, not as a failed list
                lists.cancel(); // a list download blocked on the network ends now, so the filter can stop
            }
            recordNodeStop();
            nodes = null;
            nodeTester = null;
            dnsResolver = null;
            runtime = null;
            DNSResponsePatcher.setObserver(null);
            applyIpBlock(bridge, null);
            ipBlockStatus = "";
            resolverInfo = null;
            DNSFilterManager.setUrlOpener(null);
            handler.removeCallbacksAndMessages(null);
            DNSResponsePatcher.setPausedUntil(0);
            TProxyService.TProxyStopService();
            deleteConfig();
            Socks5Bridge b = bridge;
            bridge = null;
            if (b != null) {
                Log.i(TAG, "bridge stats: " + b.stats());
                b.stop();
            }
            ownerLookups.execute(() -> ConnectionLogs.get(this).flush()); // after the lookups still queued
            FILTER_LIFE.execute(() -> {
                try {
                    DNSFilterManager.getInstance().stop();
                } catch (IOException | RuntimeException e) {
                    Log.w(TAG, "filter stop failed: " + e.getMessage());
                }
            });
            ParcelFileDescriptor old = tun;
            tun = null;
            if (keepInterface && old != null) {
                closeQuietly(heldTun);
                heldTun = old;
            } else if (!keepInterface) {
                closeQuietly(old);
                closeQuietly(heldTun);
                heldTun = null;
            }
        }
    }

    private static ThreadPoolExecutor newOwnerLookups() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(256), r -> {
            Thread t = new Thread(r, "filt3r-owner");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Remembers the name this app was just given for these addresses; an unknown owner still leaves the name behind. */
    private void rememberNames(AppId app, byte[] answer) {
        DnsAnswers.Answer parsed = DnsAnswers.parse(answer);
        if (parsed == null) {
            return;
        }
        for (InetAddress ip : parsed.addresses) {
            String text = ip.getHostAddress();
            if (app != null) {
                hostNames.put(app.key(), text, parsed.name);
            }
            addressNames.note(text, parsed.name, app == null ? null : app.key(), app == null ? null : app.label());
        }
    }

    /**
     * Names the app (or says why it is unknown), then the destination (by what that app resolved, else what any app
     * lately got for that IP, else the IP), and writes the line. The apps that lately asked for an address of an
     * unknown owner are shown, never used.
     */
    private void logConnection(AppSocket client, InetAddress dest, int port, boolean blocked, String reason) {
        AppOwner.Result found = blocked ? refusedOwners.remove(flowKey(client, dest, port)) : null;
        if (found == null) {
            found = owners.lookup(client, new InetSocketAddress(dest, port));
            if (blocked) {
                found = found.forTcp(); // a refused orphaned socket reads as unknown, the same as the gate decided
            }
        }
        AppId app = found.app;
        String ip = dest.getHostAddress();
        String name = app == null ? null : hostNames.get(app.key(), ip);
        AddressNames.Hint hint = addressNames.find(ip);
        if (name == null && hint != null) {
            name = hint.name;
        }
        boolean guess = app == null && hint != null && !hint.askers.isEmpty();
        ConnectionLog.Note note = new ConnectionLog.Note(name != null ? ip : null, found.status,
                guess ? askerKeys(hint) : null, guess ? askerText(hint) : null);
        ConnectionLogs.get(this).add(app, name != null ? name : ip, port, blocked, reason, note);
    }

    /** The package keys of the apps that asked for the address, newest first, separated by a space. */
    private static String askerKeys(AddressNames.Hint hint) {
        StringBuilder keys = new StringBuilder();
        for (AddressNames.Asker asker : hint.askers) {
            keys.append(keys.length() == 0 ? "" : " ").append(asker.key);
        }
        return keys.toString();
    }

    /** "Chrome (2 min before), Mail (just before)": the apps that asked, newest first, as the log shows them. */
    private String askerText(AddressNames.Hint hint) {
        StringBuilder text = new StringBuilder();
        for (AddressNames.Asker asker : hint.askers) {
            long minutes = asker.ageMs / 60_000;
            text.append(text.length() == 0 ? "" : ", ").append(minutes == 0
                    ? getString(R.string.qlog_hint_just_before, asker.label)
                    : getString(R.string.qlog_hint_before, asker.label, (int) minutes));
        }
        return text.toString();
    }

    private static String flowKey(AppSocket client, InetAddress dest, int port) {
        return client + ">" + dest.getHostAddress() + ":" + port;
    }
}
