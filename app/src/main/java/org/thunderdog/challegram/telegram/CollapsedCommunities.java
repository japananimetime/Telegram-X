/*
 * This file is a part of Telegram X
 * Copyright © 2014 (tgx-android@pm.me)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package org.thunderdog.challegram.telegram;

import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.Log;
import org.thunderdog.challegram.data.TD;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import me.vkryl.core.ArrayUtils;
import me.vkryl.core.reference.ReferenceList;

/**
 * Tracks the communities, chats of which the current user has collapsed into one entry
 * ({@link TdApi.Community#areChatsCollapsed}).
 *
 * TDLib only stores the flag: positions of the chats do not change, and there is no chat list for them.
 * The main chat list has to hide these chats and to draw one entry per community by itself.
 *
 * All changes are made on the TDLib thread. {@link #state()} is an immutable snapshot and may be read from any thread.
 */
public final class CollapsedCommunities implements TdlibCache.CommunityDataChangeListener {
  public interface Listener {
    /**
     * The list of collapsed communities or the list of chats in any of them has changed.
     */
    @TdlibThread
    void onCollapsedCommunitiesChanged (State state);

    /**
     * Name or photo of a collapsed community could have changed.
     */
    @TdlibThread
    default void onCollapsedCommunityUpdated (long communityId) { }
  }

  public static final class State {
    public static final State EMPTY = new State(ArrayUtils.EMPTY_LONGS, new long[0][], ArrayUtils.EMPTY_LONGS);

    /**
     * Collapsed communities in the order they are displayed.
     */
    public final long[] communityIds;
    private final long[][] chatIds;
    /**
     * Sorted identifiers of all chats that belong to collapsed communities.
     */
    public final long[] hiddenChatIds;

    private State (long[] communityIds, long[][] chatIds, long[] hiddenChatIds) {
      this.communityIds = communityIds;
      this.chatIds = chatIds;
      this.hiddenChatIds = hiddenChatIds;
    }

    public boolean isEmpty () {
      return communityIds.length == 0;
    }

    public boolean isHidden (long chatId) {
      return hiddenChatIds.length > 0 && Arrays.binarySearch(hiddenChatIds, chatId) >= 0;
    }

    /**
     * Chats of the community in the order of the community; empty, if the community is not collapsed.
     */
    public long[] chatIds (long communityId) {
      for (int i = 0; i < communityIds.length; i++) {
        if (communityIds[i] == communityId) {
          return chatIds[i];
        }
      }
      return ArrayUtils.EMPTY_LONGS;
    }

    /**
     * Collapsed community the chat belongs to, or 0.
     */
    public long findCommunityId (long chatId) {
      if (!isHidden(chatId)) {
        return 0;
      }
      for (int i = 0; i < communityIds.length; i++) {
        if (ArrayUtils.indexOf(chatIds[i], chatId) != -1) {
          return communityIds[i];
        }
      }
      return 0;
    }

    private boolean sameAs (State other) {
      return Arrays.equals(communityIds, other.communityIds) && Arrays.deepEquals(chatIds, other.chatIds);
    }
  }

  private final Tdlib tdlib;
  private final ReferenceList<Listener> listeners = new ReferenceList<>(true);

  // TDLib thread only
  private final ArrayList<TdApi.Community> collapsed = new ArrayList<>();
  private final Set<Long> pendingFullInfo = new HashSet<>();

  private volatile State state = State.EMPTY;
  private volatile boolean loadRequested;
  private volatile int loadToken;

  CollapsedCommunities (Tdlib tdlib) {
    this.tdlib = tdlib;
    tdlib.cache().addGlobalCommunityListener(this);
  }

  @AnyThread
  public @NonNull State state () {
    return state;
  }

  @AnyThread
  public void addListener (Listener listener) {
    listeners.add(listener);
    if (!loadRequested) {
      load();
    }
  }

  @AnyThread
  public void removeListener (Listener listener) {
    listeners.remove(listener);
  }

  /**
   * Whether chats of the community have to be displayed as one entry for the current user.
   */
  public static boolean isCollapsed (@Nullable TdApi.Community community) {
    if (community == null || !community.haveAccess || !community.areChatsCollapsed || community.status == null) {
      return false;
    }
    switch (community.status.getConstructor()) {
      case TdApi.CommunityMemberStatusCreator.CONSTRUCTOR:
      case TdApi.CommunityMemberStatusAdministrator.CONSTRUCTOR:
      case TdApi.CommunityMemberStatusMember.CONSTRUCTOR:
        return true;
    }
    return false;
  }

  // Loading

  @AnyThread
  private void load () {
    loadRequested = true;
    final int token = ++loadToken;
    // One request per session: later changes arrive through updateCommunity and updateCommunityFullInfo
    tdlib.awaitReadyOrWaitingForData(() ->
      tdlib.send(new TdApi.GetJoinedCommunities(), (communities, error) -> {
        if (token != loadToken) {
          return;
        }
        if (error != null) {
          Log.e("Unable to load joined communities: %s", TD.toErrorString(error));
          // Try again when the next screen asks
          loadRequested = false;
          return;
        }
        for (long communityId : communities.communityIds) {
          TdApi.Community community = tdlib.cache().community(communityId);
          if (community != null) {
            track(community);
          }
        }
        rebuild();
      })
    );
  }

  /**
   * Data of the account is gone (log out, another session of TDLib).
   */
  @TdlibThread
  void reset () {
    loadToken++;
    collapsed.clear();
    pendingFullInfo.clear();
    rebuild();
    if (loadRequested) {
      // Someone has asked before: joined communities are to be loaded again once TDLib is ready
      load();
    }
  }

  @TdlibThread
  private int indexOf (long communityId) {
    for (int i = 0; i < collapsed.size(); i++) {
      if (collapsed.get(i).id == communityId) {
        return i;
      }
    }
    return -1;
  }

  /**
   * @return true, if the community is collapsed
   */
  @TdlibThread
  private boolean track (TdApi.Community community) {
    final int index = indexOf(community.id);
    if (!isCollapsed(community)) {
      if (index != -1) {
        collapsed.remove(index);
      }
      return false;
    }
    if (index != -1) {
      collapsed.set(index, community);
    } else {
      collapsed.add(community);
    }
    if (tdlib.cache().communityFull(community.id) == null) {
      requestFullInfo(community.id);
    }
    return true;
  }

  @TdlibThread
  private void requestFullInfo (long communityId) {
    if (!pendingFullInfo.add(communityId)) {
      return;
    }
    final int token = loadToken;
    tdlib.send(new TdApi.GetCommunityFullInfo(communityId), (fullInfo, error) -> {
      if (token != loadToken) {
        return;
      }
      pendingFullInfo.remove(communityId);
      if (error != null) {
        // Chats of this community stay in the list until its full info arrives with an update
        // TODO: no retry here. After a failed request (e.g. no network) the community stays expanded
        //  until updateCommunity / updateCommunityFullInfo arrives or the app is restarted
        Log.e("Unable to load chats of the collapsed community %d: %s", communityId, TD.toErrorString(error));
        return;
      }
      // Notifies this object as well
      tdlib.cache().onCommunityFullInfoLoaded(communityId, fullInfo);
    });
  }

  @TdlibThread
  private void rebuild () {
    final int count = collapsed.size();
    final State newState;
    if (count == 0) {
      newState = State.EMPTY;
    } else {
      // Newest first, the order does not depend on the order of updates
      final ArrayList<TdApi.Community> sorted = new ArrayList<>(collapsed);
      sorted.sort((a, b) -> a.date != b.date ? Integer.compare(b.date, a.date) : Long.compare(b.id, a.id));
      final long[] communityIds = new long[count];
      final long[][] chatIds = new long[count][];
      int size = 0;
      int hiddenCount = 0;
      for (TdApi.Community community : sorted) {
        final TdApi.CommunityFullInfo fullInfo = tdlib.cache().communityFull(community.id);
        if (fullInfo == null || fullInfo.chats == null) {
          // Chats are not known yet: nothing can be hidden, so there is no entry either
          continue;
        }
        final long[] ids = new long[fullInfo.chats.length];
        for (int i = 0; i < ids.length; i++) {
          ids[i] = fullInfo.chats[i].chatId;
        }
        communityIds[size] = community.id;
        chatIds[size] = ids;
        hiddenCount += ids.length;
        size++;
      }
      if (size == 0) {
        newState = State.EMPTY;
      } else {
        final long[] hidden = new long[hiddenCount];
        int position = 0;
        for (int i = 0; i < size; i++) {
          System.arraycopy(chatIds[i], 0, hidden, position, chatIds[i].length);
          position += chatIds[i].length;
        }
        Arrays.sort(hidden);
        // A chat belongs to one community, but duplicates would break the binary search
        int uniqueCount = 0;
        for (int i = 0; i < hidden.length; i++) {
          if (i == 0 || hidden[i] != hidden[i - 1]) {
            hidden[uniqueCount++] = hidden[i];
          }
        }
        newState = new State(
          size == count ? communityIds : Arrays.copyOf(communityIds, size),
          size == count ? chatIds : Arrays.copyOf(chatIds, size),
          uniqueCount == hidden.length ? hidden : Arrays.copyOf(hidden, uniqueCount)
        );
      }
    }
    if (!state.sameAs(newState)) {
      state = newState;
      for (Listener listener : listeners) {
        listener.onCollapsedCommunitiesChanged(newState);
      }
    }
  }

  // Updates

  @Override
  @TdlibThread
  public void onCommunityUpdated (TdApi.Community community) {
    final boolean wasCollapsed = indexOf(community.id) != -1;
    final boolean isCollapsed = track(community);
    if (wasCollapsed || isCollapsed) {
      rebuild();
      if (wasCollapsed && isCollapsed) {
        for (Listener listener : listeners) {
          listener.onCollapsedCommunityUpdated(community.id);
        }
      }
    }
  }

  @Override
  @TdlibThread
  public void onCommunityFullUpdated (long id, TdApi.CommunityFullInfo community) {
    if (indexOf(id) != -1) {
      rebuild();
    }
  }
}
