package com.nyx.nyxchat.data.crypto;

import androidx.annotation.Nullable;
import androidx.room.support.AutoCloser;
import androidx.room.support.AutoClosingRoomOpenHelper;
import androidx.sqlite.db.SupportSQLiteOpenHelper;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * The one place that reaches into Room's auto-close machinery, which Kotlin cannot call: its
 * accessors are {@code internal}, so their JVM names carry a {@code $room_runtime} suffix that only
 * Java can write. They are plain public methods, so R8 keeps and renames them with this call site,
 * and a Room version that drops them fails the compile here rather than at the lock.
 *
 * What is wanted is what Room does when it closes an idle database: tell the invalidation tracker
 * that the connection is gone, so that the temp table and triggers it made on that connection are
 * made again on the next open and Flows keep emitting. Room keeps that as a callback on its
 * {@link AutoCloser}.
 */
final class RoomAutoCloseAccess {
    private RoomAutoCloseAccess() {}

    /** What the lock needs from Room's auto-close for one database. */
    interface Handle {
        /** Tells the invalidation tracker that the connection is gone, as Room's idle close does. */
        void resetTracker();

        /** The calls and transactions Room has open on the database right now. */
        int activeCalls();
    }

    /**
     * The handle for the open helper Room built the database on, or null when auto-close is not
     * enabled for that database and Room made no such helper.
     */
    @Nullable
    static Handle of(SupportSQLiteOpenHelper openHelper) {
        if (!(openHelper instanceof AutoClosingRoomOpenHelper)) return null;
        final AutoCloser autoCloser = ((AutoClosingRoomOpenHelper) openHelper).getAutoCloser$room_runtime();
        return new Handle() {
            @Override
            public void resetTracker() {
                final Function0<Unit> reset = autoCloser.getAutoCloseCallbackForTest$room_runtime();
                if (reset != null) reset.invoke();
            }

            @Override
            public int activeCalls() {
                return autoCloser.getRefCountForTest$room_runtime();
            }
        };
    }
}
