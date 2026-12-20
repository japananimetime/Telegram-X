package org.thunderdog.challegram.telegram;

import android.os.SystemClock;

import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.UiThread;
import androidx.collection.LongSparseArray;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.data.TD;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * Finds out which senders of a channel's discussion group are not members of it
 * (people who only write there through comments), so their messages can be marked.
 *
 * TDLib has no such flag on a message, so the answer costs one getChatMember per sender.
 * Requests are therefore made only for senders whose messages are on screen, one at a
 * time with a pause in between, and the answers are remembered for a while.
 */
public final class ChatNonMemberTracker {
  public static final int STATE_UNKNOWN = 0, STATE_MEMBER = 1, STATE_NON_MEMBER = 2;

  public interface Listener {
    @UiThread
    void onChatMembershipKnown (long chatId, long userId, boolean isMember);
  }

  private static final long CACHE_TTL_MS = 30 * 60 * 1000L;
  private static final long REQUEST_INTERVAL_MS = 400L;
  private static final int MAX_QUEUE_SIZE = 40;

  private static final class Entry {
    final boolean isMember;
    final long time;

    Entry (boolean isMember) {
      this.isMember = isMember;
      this.time = SystemClock.elapsedRealtime();
    }

    boolean isExpired () {
      return SystemClock.elapsedRealtime() - time > CACHE_TTL_MS;
    }
  }

  private final Tdlib tdlib;
  private final LongSparseArray<LongSparseArray<Entry>> cache = new LongSparseArray<>();
  private final ArrayDeque<long[]> queue = new ArrayDeque<>();
  private final ArrayList<WeakReference<Listener>> listeners = new ArrayList<>();
  private boolean isRequesting;

  ChatNonMemberTracker (Tdlib tdlib) {
    this.tdlib = tdlib;
  }

  /**
   * Whether non-members can write to the chat at all: only a channel's discussion group.
   */
  @AnyThread
  public boolean isTrackedChat (long chatId) {
    TdApi.Supergroup supergroup = tdlib.chatToSupergroup(chatId);
    return supergroup != null && !supergroup.isChannel && supergroup.hasLinkedChat;
  }

  @AnyThread
  public int getState (long chatId, long userId) {
    synchronized (this) {
      LongSparseArray<Entry> chat = cache.get(chatId);
      Entry entry = chat != null ? chat.get(userId) : null;
      if (entry == null || entry.isExpired()) {
        return STATE_UNKNOWN;
      }
      return entry.isMember ? STATE_MEMBER : STATE_NON_MEMBER;
    }
  }

  /**
   * Asks for the membership of the user, unless it is known or already asked for.
   * The answer comes to the listeners.
   */
  @AnyThread
  public void request (long chatId, long userId) {
    synchronized (this) {
      if (getState(chatId, userId) != STATE_UNKNOWN) {
        return;
      }
      for (long[] item : queue) {
        if (item[0] == chatId && item[1] == userId) {
          return;
        }
      }
      if (queue.size() >= MAX_QUEUE_SIZE) {
        // The user scrolled far: the oldest senders are most likely off screen by now
        queue.pollFirst();
      }
      queue.addLast(new long[] {chatId, userId});
      if (isRequesting) {
        return;
      }
      isRequesting = true;
    }
    requestNext();
  }

  private void requestNext () {
    final long[] item;
    synchronized (this) {
      item = queue.peekFirst();
      if (item == null) {
        isRequesting = false;
        return;
      }
    }
    final long chatId = item[0], userId = item[1];
    tdlib.send(new TdApi.GetChatMember(chatId, new TdApi.MessageSenderUser(userId)), (member, error) -> {
      synchronized (this) {
        queue.remove(item);
      }
      if (member != null) {
        // A failed request is not remembered: the sender simply stays unmarked
        setMembership(chatId, userId, TD.isMember(member.status, false));
      }
      tdlib.ui().postDelayed(this::requestNext, REQUEST_INTERVAL_MS);
    });
  }

  /**
   * Stores a known membership, e.g. from a member status update, and notifies the listeners.
   */
  @AnyThread
  public void setMembership (long chatId, long userId, boolean isMember) {
    synchronized (this) {
      LongSparseArray<Entry> chat = cache.get(chatId);
      if (chat == null) {
        chat = new LongSparseArray<>();
        cache.put(chatId, chat);
      }
      chat.put(userId, new Entry(isMember));
    }
    tdlib.ui().post(() -> {
      for (int i = listeners.size() - 1; i >= 0; i--) {
        Listener listener = listeners.get(i).get();
        if (listener != null) {
          listener.onChatMembershipKnown(chatId, userId, isMember);
        } else {
          listeners.remove(i);
        }
      }
    });
  }

  @UiThread
  public void addListener (@NonNull Listener listener) {
    for (WeakReference<Listener> reference : listeners) {
      if (reference.get() == listener) {
        return;
      }
    }
    listeners.add(new WeakReference<>(listener));
  }

  @UiThread
  public void removeListener (@NonNull Listener listener) {
    for (int i = listeners.size() - 1; i >= 0; i--) {
      Listener existing = listeners.get(i).get();
      if (existing == null || existing == listener) {
        listeners.remove(i);
      }
    }
  }
}
