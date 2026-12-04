package com.bridge.filt3r;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.os.Process;
import android.system.OsConstants;

import com.bridge.filt3r.core.socks.AppSocket;
import com.bridge.filt3r.core.util.AppId;
import com.bridge.filt3r.core.util.OwnerStatus;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Names the app that owns a tunnel socket, from Android's connection table. Identities are cached per run.
 * System services are read on use: the owner is built as a field of the service, before it is attached to a context.
 */
final class AppOwner {

    private final Context context;
    private final ConcurrentHashMap<Integer, AppId> names = new ConcurrentHashMap<>();

    AppOwner(Context context) {
        this.context = context;
    }

    /** The outcome of one lookup: the app, or why there is none. */
    static final class Result {
        final AppId app; // null when unknown
        final OwnerStatus status; // null when app is known

        private Result(AppId app, OwnerStatus status) {
            this.app = app;
            this.status = status;
        }

        static Result known(AppId app) {
            return new Result(app, null);
        }

        static Result unknown(OwnerStatus status) {
            return new Result(null, status);
        }

        /**
         * A TCP socket that Android gives to uid 0 is an orphan, so its owner is unknown (ADR 0008). UDP keeps uid 0:
         * a closed UDP socket gives no uid at all, so root there is a real process.
         */
        Result forTcp() {
            return app != null && app.uid() == 0 ? unknown(OwnerStatus.ROOT) : this;
        }
    }

    /**
     * The app for the socket, or null when hev named no app, or the socket is already closed
     * (browsers cancel lookups, so some DNS queries have no owner).
     *
     * @param remote the far end of the flow: the virtual DNS address for a DNS query
     */
    AppId owner(AppSocket client, InetSocketAddress remote) {
        return lookup(client, remote).app;
    }

    /** Like {@link #owner}, but an unknown owner says why. */
    Result lookup(AppSocket client, InetSocketAddress remote) {
        if (client == null) {
            return Result.unknown(OwnerStatus.NO_SOCKET);
        }
        try {
            InetSocketAddress local = new InetSocketAddress(client.ip(), client.port());
            int protocol = client.proto() == AppSocket.Proto.TCP ? OsConstants.IPPROTO_TCP : OsConstants.IPPROTO_UDP;
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            int uid = cm.getConnectionOwnerUid(protocol, local, remote);
            return uid < 0 ? Result.unknown(OwnerStatus.CLOSED) : Result.known(appId(uid));
        } catch (RuntimeException e) {
            return Result.unknown(OwnerStatus.FAILED);
        }
    }

    /** The app for a uid. The label is the app's name, "System (name)" below the app range, else "App <uid>". */
    private AppId appId(int uid) {
        AppId cached = names.get(uid);
        if (cached != null) {
            return cached;
        }
        PackageManager pm = context.getPackageManager();
        String[] pkgs = pm.getPackagesForUid(uid);
        String systemName = systemUidName(pm, uid);
        String label;
        if (pkgs != null && pkgs.length > 0) {
            try {
                label = pm.getApplicationLabel(pm.getApplicationInfo(pkgs[0], 0)).toString();
            } catch (PackageManager.NameNotFoundException e) {
                label = pkgs[0];
            }
        } else if (uid < Process.FIRST_APPLICATION_UID) {
            label = context.getString(R.string.qlog_app_system, systemName);
        } else {
            // The owner is known but Android hides the package from us.
            label = context.getString(R.string.qlog_app_uid, uid);
        }
        AppId id = AppId.of(pkgs, uid, label, systemName);
        names.put(uid, id);
        return id;
    }

    private static String systemUidName(PackageManager pm, int uid) {
        if (uid == 0) {
            return "root";
        }
        String raw = pm.getNameForUid(uid);
        return raw != null ? raw : String.valueOf(uid);
    }
}
