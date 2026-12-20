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
 *
 * File created for forum topics support
 */
package org.thunderdog.challegram.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.R;
import org.thunderdog.challegram.component.attach.CustomItemAnimator;
import org.thunderdog.challegram.component.chat.ChatHeaderView;
import org.thunderdog.challegram.component.chat.MessagesManager;
import org.thunderdog.challegram.core.Lang;
import org.thunderdog.challegram.navigation.BackHeaderButton;
import org.thunderdog.challegram.navigation.HeaderView;
import org.thunderdog.challegram.navigation.Menu;
import org.thunderdog.challegram.navigation.MoreDelegate;
import org.thunderdog.challegram.navigation.TelegramViewController;
import org.thunderdog.challegram.support.ViewSupport;
import tgx.td.ChatId;
import org.thunderdog.challegram.telegram.ChatListener;
import org.thunderdog.challegram.telegram.MessageListener;
import org.thunderdog.challegram.telegram.Tdlib;
import org.thunderdog.challegram.telegram.TdlibCache;
import org.thunderdog.challegram.telegram.TdlibSettingsManager;
import org.thunderdog.challegram.telegram.TdlibUi;
import org.thunderdog.challegram.theme.ColorId;
import org.thunderdog.challegram.tool.Screen;
import org.thunderdog.challegram.tool.UI;
import org.thunderdog.challegram.v.CustomRecyclerView;
import org.thunderdog.challegram.widget.CircleButton;
import org.thunderdog.challegram.widget.ListInfoView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.vkryl.android.AnimatorUtils;
import me.vkryl.android.widget.FrameLayoutFix;
import me.vkryl.core.StringUtils;
import me.vkryl.core.collection.IntList;
import org.thunderdog.challegram.util.StringList;
import org.thunderdog.challegram.navigation.SettingsWrapBuilder;
import org.thunderdog.challegram.util.TopicIconModifier;
import android.util.SparseIntArray;

import tgx.td.MessageId;
import tgx.td.Td;

public class ForumTopicsController extends TelegramViewController<ForumTopicsController.Arguments> implements
  Menu, MoreDelegate, View.OnClickListener, View.OnLongClickListener,
  ChatListener, MessageListener, TdlibCache.SupergroupDataChangeListener, ChatHeaderView.Callback {

  public static class Arguments {
    public final long chatId;
    public final TdApi.Chat chat;

    public Arguments (long chatId, @Nullable TdApi.Chat chat) {
      this.chatId = chatId;
      this.chat = chat;
    }

    public Arguments (TdApi.Chat chat) {
      this.chatId = chat.id;
      this.chat = chat;
    }
  }

  public ForumTopicsController (Context context, Tdlib tdlib) {
    super(context, tdlib);
  }

  private long chatId;
  private TdApi.Chat chat;

  private FrameLayoutFix contentView;
  private CustomRecyclerView recyclerView;
  private ForumTopicsAdapter adapter;
  private ItemTouchHelper pinReorderTouchHelper;
  private ListInfoView emptyView;
  private CircleButton createTopicButton;
  private ChatHeaderView headerCell;

  private List<TdApi.ForumTopic> topics;
  private List<TdApi.ForumTopic> allTopics; // For restoring after search
  private boolean isLoading;
  private boolean canLoadMore;
  private boolean isSubscribedToUpdates;
  // Pagination cursor from the last GetForumTopics response (F5)
  private int nextOffsetDate;
  private long nextOffsetMessageId;
  private int nextOffsetForumTopicId;
  private String currentSearchQuery;
  // Search shows topics whose name matches first, then matching messages (one combined list)
  private final List<TdApi.ForumTopic> searchTopicResults = new ArrayList<>();
  private List<TopicMessageSearchResult> messageSearchResults = new ArrayList<>();
  private List<TopicMessageSearchResult> unfilteredMessageResults = new ArrayList<>(); // Store original unfiltered results
  private boolean isSearchingMessages = false;
  private long lastSearchMessageId = 0; // For message search pagination
  private boolean canLoadMoreMessages = false;
  private java.util.Set<Long> selectedFilterTopicIds = new java.util.HashSet<>(); // Empty = all topics
  private CircleButton filterTopicButton;
  private boolean navigatedFromSearch = false; // Track if we navigated to a topic from search results

  // Multi-page search loading
  private static final int PAGES_PER_LOAD = 10;  // Load 10 pages at a time for better topic filtering
  private static final int RESULTS_PER_PAGE = 100;
  private static final int MAX_AUTO_RETRY = 3;  // Max auto-retry when filtered results empty
  private int pendingPageLoads = 0;  // Track remaining pages to load
  private List<TdApi.Message> pendingMessages = new ArrayList<>();  // Collect results from all pages
  private String pendingSearchQuery = null;  // Query for current batch
  private String queuedSearchQuery = null;  // Query typed while a batch was in flight (F9)
  private int filterAutoRetryCount = 0;  // Track auto-retry attempts
  private java.util.Set<Long> pendingFilterTopicIds = null;  // Filter to apply after loading more

  @Override
  protected boolean allowLeavingSearchMode () {
    // Prevent leaving search mode if we navigated to a search result and are returning
    if (navigatedFromSearch && !messageSearchResults.isEmpty()) {
      return false;
    }
    return true;
  }

  @Override
  public void setArguments (Arguments args) {
    super.setArguments(args);
    this.chatId = args.chatId;
    this.chat = args.chat;
  }

  @Override
  public int getId () {
    return R.id.controller_forumTopics;
  }

  @Override
  public CharSequence getName () {
    if (chat != null) {
      return chat.title;
    }
    return Lang.getString(R.string.Topics);
  }

  @Override
  protected int getBackButton () {
    return BackHeaderButton.TYPE_BACK;
  }

  @Override
  public View getCustomHeaderCell () {
    return headerCell;
  }

  @Override
  protected int getMenuId () {
    return R.id.menu_search;
  }

  @Override
  protected int getSearchMenuId () {
    return R.id.menu_clear;
  }

  @Override
  public void fillMenuItems (int id, HeaderView header, LinearLayout menu) {
    if (id == R.id.menu_search) {
      header.addMoreButton(menu, this);
      header.addSearchButton(menu, this);
    } else if (id == R.id.menu_clear) {
      header.addClearButton(menu, this);
    }
  }

  @Override
  public void onMenuItemPressed (int id, View view) {
    if (id == R.id.menu_btn_search) {
      openSearchMode();
    } else if (id == R.id.menu_btn_clear) {
      clearSearchInput();
    } else if (id == R.id.menu_btn_more) {
      IntList ids = new IntList(2);
      IntList icons = new IntList(2);
      StringList strings = new StringList(2);

      // View as tabs option (switch to ForumTopicTabsController)
      ids.append(R.id.btn_viewAsTabs);
      icons.append(R.drawable.baseline_swap_horiz_24);
      strings.append(R.string.ViewAsTabs);

      ids.append(R.id.btn_viewAsChat);
      icons.append(R.drawable.baseline_chat_bubble_24);
      strings.append(R.string.ViewAsChat);

      showMore(ids.get(), strings.get(), icons.get(), 0);
    }
  }

  // The "new topic" button has no use while searching and covered the result rows
  private void setCreateTopicButtonHidden (boolean hidden) {
    if (createTopicButton != null) {
      createTopicButton.setVisibility(!hidden && canCreateTopics() ? View.VISIBLE : View.GONE);
    }
  }

  @Override
  protected void onEnterSearchMode () {
    super.onEnterSearchMode();
    setCreateTopicButtonHidden(true);
  }

  @Override
  protected void onLeaveSearchMode () {
    setCreateTopicButtonHidden(false);
    navigatedFromSearch = false; // Reset navigation flag when leaving search
    currentSearchQuery = null;
    queuedSearchQuery = null;
    searchTopicResults.clear();
    messageSearchResults.clear();
    unfilteredMessageResults.clear();
    selectedFilterTopicIds.clear();
    updateFilterFabVisibility();
    if (allTopics != null) {
      topics.clear();
      topics.addAll(allTopics);
      adapter.setTopics(topics, null);
      updateEmptyView();
    }
  }

  @Override
  protected void onSearchInputChanged (String query) {
    super.onSearchInputChanged(query);
    String cleanQuery = query != null ? query.trim() : "";
    if (StringUtils.equalsOrBothEmpty(cleanQuery, currentSearchQuery)) {
      return;
    }
    currentSearchQuery = cleanQuery;
    // Topics first: it decides what the list shows for an empty query
    searchTopics(cleanQuery);
    searchMessages(cleanQuery);
  }

  private boolean isSearchingWithQuery () {
    return inSearchMode() && !StringUtils.isEmpty(currentSearchQuery);
  }

  /** Whether results of a search for {@code query} are still what the screen is waiting for. */
  private boolean isCurrentSearch (String query) {
    return inSearchMode() && !StringUtils.isEmpty(query) && query.equals(currentSearchQuery);
  }

  private void searchTopics (String query) {
    searchTopicResults.clear();
    if (StringUtils.isEmpty(query)) {
      // Empty query: the plain topic list
      adapter.setTopics(topics, null);
      updateEmptyView();
      return;
    }

    // Loaded topics are matched right away...
    final String lowerQuery = query.toLowerCase();
    final List<TdApi.ForumTopic> source = allTopics != null && !allTopics.isEmpty() ? allTopics : topics;
    for (TdApi.ForumTopic topic : source) {
      if (topic.info.name.toLowerCase().contains(lowerQuery)) {
        searchTopicResults.add(topic);
      }
    }
    adapter.setSearchResults(searchTopicResults, messageSearchResults, query);

    // ...and the server is asked too, because only the first pages of topics are loaded
    tdlib.client().send(new TdApi.GetForumTopics(chatId, query, 0, false, false, 0, 0, 0, 20), result -> {
      if (result.getConstructor() != TdApi.ForumTopics.CONSTRUCTOR) {
        return;
      }
      final TdApi.ForumTopic[] found = ((TdApi.ForumTopics) result).topics;
      UI.post(() -> {
        if (isDestroyed() || !isCurrentSearch(query)) return;
        boolean added = false;
        for (TdApi.ForumTopic topic : found) {
          boolean known = false;
          for (TdApi.ForumTopic existing : searchTopicResults) {
            if (existing.info.forumTopicId == topic.info.forumTopicId) {
              known = true;
              break;
            }
          }
          if (!known) {
            searchTopicResults.add(topic);
            added = true;
          }
        }
        if (added) {
          adapter.setSearchResults(searchTopicResults, messageSearchResults, query);
          updateEmptyViewForSearch();
        }
      });
    });
  }

  private void searchMessages (String query) {
    if (StringUtils.isEmpty(query)) {
      // searchTopics() has already put the plain topic list back
      messageSearchResults.clear();
      unfilteredMessageResults.clear();
      lastSearchMessageId = 0;
      canLoadMoreMessages = false;
      updateFilterFabVisibility();
      return;
    }

    if (isSearchingMessages) {
      // A batch is already in flight; remember the query and restart once it finishes (F9)
      queuedSearchQuery = query;
      return;
    }
    isSearchingMessages = true;

    // Reset pagination for new search
    lastSearchMessageId = 0;
    canLoadMoreMessages = false;
    messageSearchResults.clear();
    // The adapter renders this list; notify right away so RecyclerView
    // can't observe a shrunk list before the async results arrive (F9)
    adapter.setSearchResults(searchTopicResults, messageSearchResults, query);

    // Reset multi-page loading state
    pendingMessages.clear();
    pendingPageLoads = PAGES_PER_LOAD;
    pendingSearchQuery = query;

    // Show loading state (the spinner in the clear button is enough when topics already matched)
    if (searchTopicResults.isEmpty()) {
      emptyView.setVisibility(View.VISIBLE);
      emptyView.showInfo(Lang.getString(R.string.ForumSearching));
    } else {
      emptyView.setVisibility(View.GONE);
    }
    setClearButtonSearchInProgress(true);

    // Start loading first page (will chain-load remaining pages)
    loadMessagePage(query, 0, false);
  }

  private void loadMessagePage (String query, long fromMessageId, boolean isAppending) {
    tdlib.client().send(new TdApi.SearchChatMessages(
      chatId,
      null, // topicId - null to search all topics
      query,
      null, // senderId
      fromMessageId, // fromMessageId for pagination
      0, // offset
      RESULTS_PER_PAGE, // limit
      null // filter
    ), result -> {
      if (result.getConstructor() == TdApi.FoundChatMessages.CONSTRUCTOR) {
        TdApi.FoundChatMessages foundMessages = (TdApi.FoundChatMessages) result;

        // Collect messages from this page
        synchronized (pendingMessages) {
          java.util.Collections.addAll(pendingMessages, foundMessages.messages);
        }

        pendingPageLoads--;

        // Store pagination cursor for later "load more"
        lastSearchMessageId = foundMessages.nextFromMessageId;

        // Continue loading more pages if available and within limit
        if (foundMessages.nextFromMessageId != 0 && pendingPageLoads > 0) {
          loadMessagePage(query, foundMessages.nextFromMessageId, isAppending);
        } else {
          // All pages loaded (or no more results)
          canLoadMoreMessages = foundMessages.nextFromMessageId != 0;
          finalizeBatchSearch(query, isAppending);
        }
      } else {
        // Error - finalize with what we have
        canLoadMoreMessages = false;
        finalizeBatchSearch(query, isAppending);
      }
    });
  }

  private void finalizeBatchSearch (String query, boolean isAppending) {
    // Convert collected messages to array and process
    TdApi.Message[] messages;
    synchronized (pendingMessages) {
      messages = pendingMessages.toArray(new TdApi.Message[0]);
      pendingMessages.clear();
    }

    // Check if there's a pending filter to apply after processing
    final java.util.Set<Long> filterToApply = pendingFilterTopicIds;

    processMessageSearchResults(messages, query, isAppending);

    // Re-apply pending filter if any (for auto-retry scenario)
    if (filterToApply != null && !filterToApply.isEmpty()) {
      UI.post(() -> applyTopicFilter(filterToApply, true));
    }
  }

  private void loadMoreMessages () {
    if (isSearchingMessages || !canLoadMoreMessages || StringUtils.isEmpty(currentSearchQuery)) {
      return;
    }
    isSearchingMessages = true;

    // Reset multi-page loading state for batch load
    pendingMessages.clear();
    pendingPageLoads = PAGES_PER_LOAD;
    pendingSearchQuery = currentSearchQuery;

    // Start loading from last position (will chain-load remaining pages)
    loadMessagePage(currentSearchQuery, lastSearchMessageId, true);
  }

  /**
   * Restarts a message search if the query changed while a batch was in flight (F9).
   * @return true if a new search was started and the finished batch should be discarded
   */
  private boolean maybeRestartQueuedSearch (String finishedQuery) {
    if (queuedSearchQuery != null) {
      String query = queuedSearchQuery;
      queuedSearchQuery = null;
      if (!StringUtils.equalsOrBothEmpty(query, finishedQuery)) {
        searchMessages(query);
        return true;
      }
    }
    return false;
  }

  private void processMessageSearchResults (TdApi.Message[] messages, String query, boolean append) {
    // Flat list: show ALL messages, not grouped by topic
    if (messages.length == 0) {
      UI.post(() -> {
        if (isDestroyed()) return;
        isSearchingMessages = false;
        setClearButtonSearchInProgress(false);
        // If the query changed mid-batch, restart and discard this stale batch (F9)
        if (maybeRestartQueuedSearch(query)) {
          return;
        }
        if (!isCurrentSearch(query)) {
          // The query was cleared or search was closed while this batch was loading
          return;
        }
        if (!append) {
          messageSearchResults.clear();
          adapter.setSearchResults(searchTopicResults, messageSearchResults, query);
        }
        updateEmptyViewForSearch();
      });
      return;
    }

    // Collect unique topic IDs to fetch
    Map<Long, TdApi.ForumTopic> topicCache = new HashMap<>();
    java.util.Set<Long> topicIdsToFetch = new java.util.HashSet<>();

    // First pass: check cache and collect IDs to fetch
    for (TdApi.Message message : messages) {
      long topicId = 0;
      if (message.topicId != null && message.topicId instanceof TdApi.MessageTopicForum) {
        topicId = ((TdApi.MessageTopicForum) message.topicId).forumTopicId;
      }
      if (topicId != 0 && !topicCache.containsKey(topicId)) {
        // Check cached allTopics first
        TdApi.ForumTopic cachedTopic = null;
        if (allTopics != null) {
          for (TdApi.ForumTopic t : allTopics) {
            if (t.info.forumTopicId == topicId) {
              cachedTopic = t;
              break;
            }
          }
        }
        if (cachedTopic != null) {
          topicCache.put(topicId, cachedTopic);
        } else {
          topicIdsToFetch.add(topicId);
        }
      }
    }

    // If all topics are cached, build results directly
    if (topicIdsToFetch.isEmpty()) {
      buildFlatMessageResults(messages, topicCache, query, append);
      return;
    }

    // Fetch missing topics
    int[] pending = {topicIdsToFetch.size()};
    boolean finalAppend = append;
    for (Long topicId : topicIdsToFetch) {
      tdlib.client().send(new TdApi.GetForumTopic(chatId, topicId.intValue()), topicResult -> {
        if (topicResult.getConstructor() == TdApi.ForumTopic.CONSTRUCTOR) {
          TdApi.ForumTopic topic = (TdApi.ForumTopic) topicResult;
          synchronized (topicCache) {
            topicCache.put(topicId, topic);
          }
        }
        pending[0]--;
        if (pending[0] == 0) {
          buildFlatMessageResults(messages, topicCache, query, finalAppend);
        }
      });
    }
  }

  private void buildFlatMessageResults (TdApi.Message[] messages, Map<Long, TdApi.ForumTopic> topicCache, String query, boolean append) {
    List<TopicMessageSearchResult> results = new ArrayList<>();
    for (TdApi.Message message : messages) {
      long topicId = 0;
      if (message.topicId != null && message.topicId instanceof TdApi.MessageTopicForum) {
        topicId = ((TdApi.MessageTopicForum) message.topicId).forumTopicId;
      }
      TdApi.ForumTopic topic = topicCache.get(topicId);
      if (topic != null) {
        results.add(new TopicMessageSearchResult(topic, message, query));
      }
    }
    finalizeMessageSearchResults(results, query, append);
  }

  private void finalizeMessageSearchResults (List<TopicMessageSearchResult> results, String query, boolean append) {
    UI.post(() -> {
      if (isDestroyed()) return;
      isSearchingMessages = false;
      setClearButtonSearchInProgress(false);
      // If the query changed mid-batch, restart and discard this stale batch (F9)
      if (maybeRestartQueuedSearch(query)) {
        return;
      }
      if (!isCurrentSearch(query)) {
        // The query was cleared or search was closed while this batch was loading
        return;
      }
      if (!append) {
        // New search - store in unfiltered list and reset filter
        unfilteredMessageResults.clear();
        unfilteredMessageResults.addAll(results);
        selectedFilterTopicIds.clear();
        messageSearchResults.clear();
        messageSearchResults.addAll(results);
      } else {
        // Pagination - add to unfiltered list
        unfilteredMessageResults.addAll(results);
        // If filter is active, only add results that match
        if (!selectedFilterTopicIds.isEmpty()) {
          for (TopicMessageSearchResult result : results) {
            long topicId = result.topic.info.forumTopicId;
            if (selectedFilterTopicIds.contains(topicId)) {
              messageSearchResults.add(result);
            }
          }
        } else {
          messageSearchResults.addAll(results);
        }
      }

      if (append && !results.isEmpty()) {
        // Notify only about new items for better performance
        int insertedCount = (!selectedFilterTopicIds.isEmpty())
          ? (int) results.stream().filter(r -> selectedFilterTopicIds.contains((long) r.topic.info.forumTopicId)).count()
          : results.size();
        if (insertedCount > 0) {
          adapter.notifyMessagesInserted(insertedCount);
        }
      } else {
        adapter.setSearchResults(searchTopicResults, messageSearchResults, query);
      }
      updateEmptyViewForSearch();

      // Show filter FAB when there are results
      updateFilterFabVisibility();
    });
  }

  private void updateEmptyViewForSearch () {
    if (messageSearchResults.isEmpty() && searchTopicResults.isEmpty()) {
      emptyView.setVisibility(View.VISIBLE);
      emptyView.showInfo(Lang.getString(isSearchingMessages ? R.string.ForumSearching : R.string.NothingFound));
    } else {
      emptyView.setVisibility(View.GONE);
    }
  }

  private void updateFilterFabVisibility () {
    if (filterTopicButton == null) return;

    // Show filter FAB only when in message search mode with results
    boolean shouldShow = !unfilteredMessageResults.isEmpty() && isSearchingWithQuery();
    filterTopicButton.setVisibility(shouldShow ? View.VISIBLE : View.GONE);

    // Reset FAB color if filter was cleared
    if (!shouldShow || selectedFilterTopicIds.isEmpty()) {
      filterTopicButton.init(R.drawable.baseline_tune_24, 56f, 4f, ColorId.circleButtonRegular, ColorId.circleButtonRegularIcon);
    }
  }

  @Override
  public boolean performOnBackPressed (boolean fromTop, boolean commit) {
    if (inSearchMode()) {
      if (commit) {
        closeSearchMode(null);
      }
      return true;
    }
    return super.performOnBackPressed(fromTop, commit);
  }

  @Override
  protected View onCreateView (Context context) {
    contentView = new FrameLayoutFix(context);
    contentView.setLayoutParams(FrameLayoutFix.newParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    ViewSupport.setThemedBackground(contentView, ColorId.filling);

    // Create header view for clickable chat header
    headerCell = new ChatHeaderView(context, tdlib, this);
    headerCell.setCallback(this);
    // Set inner margins to prevent title overlap with menu buttons
    // Right margin: 48dp (more button) + 48dp (search button) + 8dp (padding) = 104dp
    headerCell.setInnerMargins(Screen.dp(56f), Screen.dp(104f));
    if (chat != null) {
      headerCell.setChat(tdlib, chat, null, null);
    }

    topics = new ArrayList<>();
    adapter = new ForumTopicsAdapter(this);

    recyclerView = new CustomRecyclerView(context);
    recyclerView.setLayoutParams(FrameLayoutFix.newParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    recyclerView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
    recyclerView.setAdapter(adapter);
    recyclerView.setItemAnimator(new CustomItemAnimator(AnimatorUtils.DECELERATE_INTERPOLATOR, 180l));
    // Admin-only drag-reorder of PINNED topics (#845). Drag is restricted to the
    // contiguous pinned prefix; on drop we send TdApi.SetPinnedForumTopics with the
    // new order. canManageTopics() is the same gate used for pin/unpin.
    pinReorderTouchHelper = new ItemTouchHelper(new PinReorderCallback());
    pinReorderTouchHelper.attachToRecyclerView(recyclerView);
    recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
      @Override
      public void onScrolled (@NonNull RecyclerView recyclerView, int dx, int dy) {
        LinearLayoutManager manager = (LinearLayoutManager) recyclerView.getLayoutManager();
        if (manager == null) return;

        int lastVisible = manager.findLastVisibleItemPosition();

        // Handle message search pagination
        if (isSearchingWithQuery()) {
          if (canLoadMoreMessages && !isSearchingMessages && lastVisible >= adapter.getItemCount() - 5) {
            loadMoreMessages();
          }
        }
        // Handle topic list pagination
        else if (canLoadMore && !isLoading) {
          if (lastVisible >= topics.size() - 5) {
            loadMoreTopics();
          }
        }
      }
    });

    emptyView = new ListInfoView(context);
    emptyView.setLayoutParams(FrameLayoutFix.newParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    emptyView.showInfo(Lang.getString(R.string.LoadingTopics));

    contentView.addView(emptyView);
    contentView.addView(recyclerView);

    // Create topic FAB button
    int padding = Screen.dp(4f);
    FrameLayoutFix.LayoutParams fabParams = FrameLayoutFix.newParams(
      Screen.dp(56f) + padding * 2,
      Screen.dp(56f) + padding * 2,
      Gravity.RIGHT | Gravity.BOTTOM
    );
    fabParams.rightMargin = fabParams.bottomMargin = Screen.dp(16f) - padding;

    createTopicButton = new CircleButton(context);
    createTopicButton.setId(R.id.btn_createTopic);
    createTopicButton.setOnClickListener(this);
    createTopicButton.init(R.drawable.baseline_add_24, 56f, 4f, ColorId.circleButtonRegular, ColorId.circleButtonRegularIcon);
    createTopicButton.setLayoutParams(fabParams);
    addThemeInvalidateListener(createTopicButton);
    contentView.addView(createTopicButton);
    // Hide FAB if user can't create topics
    createTopicButton.setVisibility(canCreateTopics() ? View.VISIBLE : View.GONE);

    // Filter topic FAB button (positioned above create button)
    FrameLayoutFix.LayoutParams filterFabParams = FrameLayoutFix.newParams(
      Screen.dp(56f) + padding * 2,
      Screen.dp(56f) + padding * 2,
      Gravity.RIGHT | Gravity.BOTTOM
    );
    filterFabParams.rightMargin = Screen.dp(16f) - padding;
    filterFabParams.bottomMargin = Screen.dp(16f) - padding; // Takes the place of the create button, which is hidden during search

    filterTopicButton = new CircleButton(context);
    filterTopicButton.setId(R.id.btn_filterTopic);
    filterTopicButton.setOnClickListener(this);
    filterTopicButton.init(R.drawable.baseline_tune_24, 56f, 4f, ColorId.circleButtonRegular, ColorId.circleButtonRegularIcon);
    filterTopicButton.setLayoutParams(filterFabParams);
    addThemeInvalidateListener(filterTopicButton);
    contentView.addView(filterTopicButton);
    // Initially hidden - show only during message search mode
    filterTopicButton.setVisibility(View.GONE);

    loadTopics();

    return contentView;
  }

  @Override
  public void destroy () {
    super.destroy();
    if (isSubscribedToUpdates) {
      tdlib.listeners().unsubscribeFromChatUpdates(chatId, this);
      tdlib.listeners().unsubscribeFromMessageUpdates(chatId, this);
      tdlib.cache().unsubscribeFromSupergroupUpdates(ChatId.toSupergroupId(chatId), this);
      isSubscribedToUpdates = false;
    }
    if (headerCell != null) {
      headerCell.performDestroy();
    }
  }

  @Override
  public void onMoreItemPressed (int id) {
    if (id == R.id.btn_viewAsTabs) {
      // Save preference for tabs view
      tdlib.settings().setForumViewPreference(chatId, TdlibSettingsManager.FORUM_VIEW_TABS);
      // Switch to tabs view (ForumTopicTabsController)
      ForumTopicTabsController tabsController = new ForumTopicTabsController(context, tdlib);
      tabsController.setArguments(new ForumTopicTabsController.Arguments(chat));
      // Navigate and remove this controller from stack
      tabsController.addOneShotFocusListener(() -> {
        tabsController.destroyStackItemAt(tabsController.stackSize() - 2);
      });
      navigateTo(tabsController);
    } else if (id == R.id.btn_viewAsChat) {
      // Set viewAsTopics to false and open as unified chat
      tdlib.client().send(new TdApi.ToggleChatViewAsTopics(chatId, false), result -> {
        if (result.getConstructor() == TdApi.Ok.CONSTRUCTOR) {
          tdlib.ui().post(() -> {
            // Create MessagesController directly to prevent re-opening in tabs mode
            MessagesController messagesController = new MessagesController(context, tdlib);
            messagesController.setArguments(new MessagesController.Arguments(null, chat, null, null, null, 0, null));
            // Remove this controller from stack after transition
            messagesController.addOneShotFocusListener(() -> {
              messagesController.destroyStackItemAt(messagesController.stackSize() - 2);
            });
            navigateTo(messagesController);
          });
        }
      });
    }
  }

  @Override
  public void onChatHeaderClick () {
    if (chat != null) {
      ProfileController controller = new ProfileController(context, tdlib);
      controller.setShareCustomHeaderView(true);
      controller.setArguments(new ProfileController.Args(chat, null, false));
      navigateTo(controller);
    }
  }

  private void loadTopics () {
    if (isLoading) return;
    isLoading = true;

    if (!isSubscribedToUpdates) {
      tdlib.listeners().subscribeToChatUpdates(chatId, this);
      tdlib.listeners().subscribeToMessageUpdates(chatId, this);
      tdlib.cache().subscribeToSupergroupUpdates(ChatId.toSupergroupId(chatId), this);
      isSubscribedToUpdates = true;
    }

    // First, try to show cached topics immediately for instant display
    List<TdApi.ForumTopic> cachedTopics = tdlib.getCachedForumTopics(chatId);
    if (cachedTopics != null && !cachedTopics.isEmpty()) {
      topics.clear();
      topics.addAll(cachedTopics);
      allTopics = new ArrayList<>(topics);
      adapter.refreshTopics(topics);
      updateEmptyView();
    }

    // Then refresh from network in background
    tdlib.client().send(new TdApi.GetForumTopics(chatId, "", 0, false, false, 0, 0, 0, 100), result -> {
      if (result.getConstructor() == TdApi.ForumTopics.CONSTRUCTOR) {
        TdApi.ForumTopics forumTopics = (TdApi.ForumTopics) result;
        UI.post(() -> {
          if (isDestroyed()) return;
          final List<TdApi.ForumTopic> previousTopics = new ArrayList<>(topics);
          topics.clear();
          for (TdApi.ForumTopic topic : forumTopics.topics) {
            topics.add(topic);
          }
          // Save all topics for search restore
          allTopics = new ArrayList<>(topics);
          // Keep the response cursor for load-more (F5)
          nextOffsetDate = forumTopics.nextOffsetDate;
          nextOffsetMessageId = forumTopics.nextOffsetMessageId;
          nextOffsetForumTopicId = forumTopics.nextOffsetForumTopicId;
          canLoadMore = forumTopics.topics.length > 0 &&
                        forumTopics.nextOffsetMessageId != 0;
          // Update cache
          tdlib.updateForumTopicsCache(chatId, topics);
          if (adapter.isShowingTopics(topics)) {
            // Already on screen (cached snapshot): apply the fresh data as a diff so only
            // rows that actually changed move/redraw, instead of a full visible reset.
            dispatchTopicsDiff(previousTopics);
          } else {
            adapter.refreshTopics(topics);
          }
          isLoading = false;
          updateEmptyView();
        });
      } else {
        UI.post(() -> {
          if (isDestroyed()) return;
          isLoading = false;
          updateEmptyView();
        });
      }
    });
  }

  /**
   * Dispatches the difference between {@code oldTopics} and the current {@link #topics}
   * to the adapter (which shares the {@link #topics} list instance).
   */
  private void dispatchTopicsDiff (final List<TdApi.ForumTopic> oldTopics) {
    if (adapter == null) return;
    final List<TdApi.ForumTopic> newTopics = new ArrayList<>(topics);
    DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
      @Override
      public int getOldListSize () {
        return oldTopics.size();
      }

      @Override
      public int getNewListSize () {
        return newTopics.size();
      }

      @Override
      public boolean areItemsTheSame (int oldItemPosition, int newItemPosition) {
        return oldTopics.get(oldItemPosition).info.forumTopicId == newTopics.get(newItemPosition).info.forumTopicId;
      }

      @Override
      public boolean areContentsTheSame (int oldItemPosition, int newItemPosition) {
        return isSameTopicRow(oldTopics.get(oldItemPosition), newTopics.get(newItemPosition));
      }
    }, true);
    diff.dispatchUpdatesTo(adapter);
  }

  /** Whether two topic snapshots would render the same {@link ForumTopicView} row. */
  private static boolean isSameTopicRow (TdApi.ForumTopic a, TdApi.ForumTopic b) {
    if (a == b) return true;
    if (a.isPinned != b.isPinned || a.unreadCount != b.unreadCount ||
        a.unreadMentionCount != b.unreadMentionCount || a.unreadReactionCount != b.unreadReactionCount ||
        a.lastReadInboxMessageId != b.lastReadInboxMessageId || a.lastReadOutboxMessageId != b.lastReadOutboxMessageId) {
      return false;
    }
    TdApi.ForumTopicInfo ai = a.info, bi = b.info;
    if (ai.isClosed != bi.isClosed || ai.isHidden != bi.isHidden || !ai.name.equals(bi.name)) {
      return false;
    }
    if ((ai.icon == null) != (bi.icon == null) ||
        (ai.icon != null && (ai.icon.color != bi.icon.color || ai.icon.customEmojiId != bi.icon.customEmojiId))) {
      return false;
    }
    if (!isSameMessagePreview(a.lastMessage, b.lastMessage)) {
      return false;
    }
    TdApi.DraftMessage ad = a.draftMessage, bd = b.draftMessage;
    if ((ad == null) != (bd == null) || (ad != null && (ad.date != bd.date || !Td.equalsTo(ad, bd)))) {
      return false;
    }
    TdApi.ChatNotificationSettings an = a.notificationSettings, bn = b.notificationSettings;
    if ((an == null) != (bn == null) ||
        (an != null && (an.useDefaultMuteFor != bn.useDefaultMuteFor || an.muteFor != bn.muteFor))) {
      return false;
    }
    return true;
  }

  private static boolean isSameMessagePreview (@Nullable TdApi.Message a, @Nullable TdApi.Message b) {
    if (a == b) return true;
    if (a == null || b == null) return false;
    if (a.id != b.id || a.editDate != b.editDate || a.isOutgoing != b.isOutgoing ||
        (a.sendingState == null) != (b.sendingState == null)) {
      return false;
    }
    if ((a.content == null) != (b.content == null) ||
        (a.content != null && a.content.getConstructor() != b.content.getConstructor())) {
      return false;
    }
    if (a.content != null && a.content.getConstructor() == TdApi.MessageText.CONSTRUCTOR) {
      return ((TdApi.MessageText) a.content).text.text.equals(((TdApi.MessageText) b.content).text.text);
    }
    return true;
  }

  private static int indexOfTopic (List<TdApi.ForumTopic> list, long forumTopicId) {
    if (list != null) {
      for (int i = 0; i < list.size(); i++) {
        if (list.get(i).info.forumTopicId == forumTopicId) {
          return i;
        }
      }
    }
    return -1;
  }

  private void loadMoreTopics () {
    if (isLoading || !canLoadMore || topics.isEmpty()) return;
    isLoading = true;

    // Use the cursor returned by the previous GetForumTopics response (F5),
    // instead of reconstructing offsets from the last topic's lastMessage.
    tdlib.client().send(new TdApi.GetForumTopics(chatId, "", 0, false, false, nextOffsetDate, nextOffsetMessageId, nextOffsetForumTopicId, 100), result -> {
      if (result.getConstructor() == TdApi.ForumTopics.CONSTRUCTOR) {
        TdApi.ForumTopics forumTopics = (TdApi.ForumTopics) result;
        UI.post(() -> {
          if (isDestroyed()) return;
          // Dedup before insert, so load-more can't create duplicate rows or
          // desync notifyItemRangeInserted.
          int added = 0;
          for (TdApi.ForumTopic topic : forumTopics.topics) {
            if (indexOfTopic(topics, topic.info.forumTopicId) == -1) {
              topics.add(topic);
              added++;
            }
            if (allTopics != null && indexOfTopic(allTopics, topic.info.forumTopicId) == -1) {
              allTopics.add(topic);
            }
          }
          nextOffsetDate = forumTopics.nextOffsetDate;
          nextOffsetMessageId = forumTopics.nextOffsetMessageId;
          nextOffsetForumTopicId = forumTopics.nextOffsetForumTopicId;
          canLoadMore = forumTopics.topics.length > 0 &&
                        forumTopics.nextOffsetMessageId != 0;
          tdlib.updateForumTopicsCache(chatId, allTopics != null ? allTopics : topics);
          if (added > 0 && adapter != null) {
            adapter.topicsInserted(topics.size() - added, added);
          }
          isLoading = false;
        });
      } else {
        UI.post(() -> {
          if (isDestroyed()) return;
          isLoading = false;
        });
      }
    });
  }

  private void updateEmptyView () {
    if (topics.isEmpty()) {
      emptyView.setVisibility(View.VISIBLE);
      emptyView.showInfo(Lang.getString(R.string.NoTopics));
    } else {
      emptyView.setVisibility(View.GONE);
    }
  }

  @Override
  public void onClick (View v) {
    int id = v.getId();
    if (id == R.id.btn_createTopic) {
      showCreateTopicDialog();
      return;
    }
    if (id == R.id.btn_filterTopic) {
      showTopicFilterOptions();
      return;
    }
    Object tag = v.getTag();
    if (tag instanceof TopicMessageSearchResult) {
      TopicMessageSearchResult result = (TopicMessageSearchResult) tag;
      openTopicAtMessage(result.topic, result.foundMessage);
    } else if (tag instanceof TdApi.ForumTopic) {
      TdApi.ForumTopic topic = (TdApi.ForumTopic) tag;
      openTopic(topic);
    }
  }

  @Override
  public boolean onLongClick (View v) {
    Object tag = v.getTag();
    if (tag instanceof TdApi.ForumTopic) {
      TdApi.ForumTopic topic = (TdApi.ForumTopic) tag;
      showTopicOptions(topic);
      return true;
    }
    return false;
  }

  private void openTopic (TdApi.ForumTopic topic) {
    MessagesController controller = new MessagesController(context, tdlib);

    // Calculate highlight position based on topic's last read message
    MessageId highlightMessageId = null;
    int highlightMode = MessagesManager.HIGHLIGHT_MODE_NONE;

    if (topic.unreadCount > 0 && topic.lastReadInboxMessageId != 0) {
      // There are unread messages - scroll to first unread
      highlightMessageId = new MessageId(chatId, topic.lastReadInboxMessageId);
      highlightMode = MessagesManager.HIGHLIGHT_MODE_UNREAD;
    } else if (topic.lastReadInboxMessageId == 0 && topic.unreadCount > 0) {
      // No messages have been read yet - scroll to the beginning of the topic. The topic's
      // root (its "topic created" service message) has the topic id as server message id;
      // MessageId.MIN_VALID_ID is not a real message and GetForumTopicHistory around it
      // came back empty for large topics, leaving the screen without any messages.
      highlightMessageId = new MessageId(chatId, MessageId.fromServerMessageId(topic.info.forumTopicId));
      highlightMode = MessagesManager.HIGHLIGHT_MODE_UNREAD;
    }
    // If all messages are read (unreadCount == 0), highlightMessageId stays null
    // which will open at the bottom (most recent messages)

    MessagesController.Arguments args = new MessagesController.Arguments(
      null, // chatList
      chat,
      null, // threadInfo - will use topicId instead
      new TdApi.MessageTopicForum(topic.info.forumTopicId),
      highlightMessageId,
      highlightMode,
      null // filter
    );
    args.setForumTopic(topic);
    controller.setArguments(args);
    navigateTo(controller);
  }

  private void openTopicAtMessage (TdApi.ForumTopic topic, TdApi.Message message) {
    MessagesController controller = new MessagesController(context, tdlib);

    // Navigate to the specific found message with highlight
    MessageId highlightMessageId = new MessageId(chatId, message.id);
    int highlightMode = MessagesManager.HIGHLIGHT_MODE_NORMAL;

    MessagesController.Arguments args = new MessagesController.Arguments(
      null, // chatList
      chat,
      null, // threadInfo - will use topicId instead
      new TdApi.MessageTopicForum(topic.info.forumTopicId),
      highlightMessageId,
      highlightMode,
      null // filter
    );
    args.setForumTopic(topic);
    controller.setArguments(args);
    navigatedFromSearch = true; // Mark that we're navigating from search results
    navigateTo(controller);
  }

  private void showTopicOptions (TdApi.ForumTopic topic) {
    IntList ids = new IntList(5);
    IntList icons = new IntList(5);
    IntList colors = new IntList(5);
    ArrayList<String> strings = new ArrayList<>();

    boolean canManage = canManageTopics();

    // Admin-only: Pin/Unpin
    if (canManage) {
      if (topic.isPinned) {
        ids.append(R.id.btn_unpinTopic);
        icons.append(R.drawable.deproko_baseline_pin_undo_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.UnpinTopic));
      } else {
        ids.append(R.id.btn_pinTopic);
        icons.append(R.drawable.deproko_baseline_pin_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.PinTopic));
      }

      // Admin-only: Reorder pinned topics — only meaningful with >1 pinned topic.
      // This is the explicit affordance that starts drag-reorder, since long-press
      // itself is reserved for this options menu (#845).
      if (pinnedTopicCount() > 1) {
        ids.append(R.id.btn_reorderPinnedTopics);
        icons.append(R.drawable.dotvhs_baseline_folders_reorder_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.HoldAndDragToReorder));
      }

      // Admin-only: Close/Reopen
      if (topic.info.isClosed) {
        ids.append(R.id.btn_reopenTopic);
        icons.append(R.drawable.baseline_lock_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.ReopenTopic));
      } else {
        ids.append(R.id.btn_closeTopic);
        icons.append(R.drawable.baseline_lock_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.CloseTopic));
      }

      // Admin-only: Hide/Unhide — only the General topic can be hidden (it is
      // pinned above the list and closed when hidden). TdApi.isHidden is only
      // meaningful for the General topic. Sends ToggleGeneralForumTopicIsHidden.
      if (topic.info.isGeneral) {
        if (topic.info.isHidden) {
          ids.append(R.id.btn_unhideTopic);
          icons.append(R.drawable.baseline_visibility_24);
          colors.append(OptionColor.NORMAL);
          strings.add(Lang.getString(R.string.UnhideGeneralTopic));
        } else {
          ids.append(R.id.btn_hideTopic);
          icons.append(R.drawable.baseline_eye_off_24);
          colors.append(OptionColor.NORMAL);
          strings.add(Lang.getString(R.string.HideGeneralTopic));
        }
      }
    }

    // Notifications (always available for members)
    boolean isMuted = topic.notificationSettings != null && topic.notificationSettings.muteFor > 0;
    ids.append(R.id.btn_notifications);
    icons.append(isMuted ? R.drawable.baseline_notifications_off_24 : R.drawable.baseline_notifications_24);
    colors.append(OptionColor.NORMAL);
    strings.add(Lang.getString(isMuted ? R.string.Unmute : R.string.Mute));

    // Copy link to the topic (always available). Resolves via GetForumTopicLink.
    ids.append(R.id.btn_copyLink);
    icons.append(R.drawable.baseline_link_24);
    colors.append(OptionColor.NORMAL);
    strings.add(Lang.getString(R.string.CopyLink));

    // Admin-only: Edit
    if (canManage) {
      ids.append(R.id.btn_editTopic);
      icons.append(R.drawable.baseline_edit_24);
      colors.append(OptionColor.NORMAL);
      strings.add(Lang.getString(R.string.EditTopic));

      // Admin-only: Change Icon (not for General topic)
      if (!topic.info.isGeneral) {
        ids.append(R.id.btn_editTopicIcon);
        icons.append(R.drawable.baseline_palette_24);
        colors.append(OptionColor.NORMAL);
        strings.add(Lang.getString(R.string.ChangeTopicIcon));
      }

      // Admin-only: Delete
      if (!topic.info.isGeneral) {
        ids.append(R.id.btn_deleteTopic);
        icons.append(R.drawable.baseline_delete_24);
        colors.append(OptionColor.RED);
        strings.add(Lang.getString(R.string.DeleteTopic));
      }
    }

    showOptions(topic.info.name, ids.get(), strings.toArray(new String[0]), colors.get(), icons.get(), (itemView, id) -> {
      if (id == R.id.btn_pinTopic) {
        toggleTopicPinned(topic, true);
      } else if (id == R.id.btn_unpinTopic) {
        toggleTopicPinned(topic, false);
      } else if (id == R.id.btn_reorderPinnedTopics) {
        startPinnedReorder(topic);
      } else if (id == R.id.btn_closeTopic) {
        toggleTopicClosed(topic, true);
      } else if (id == R.id.btn_reopenTopic) {
        toggleTopicClosed(topic, false);
      } else if (id == R.id.btn_hideTopic) {
        toggleGeneralTopicHidden(topic, true);
      } else if (id == R.id.btn_unhideTopic) {
        toggleGeneralTopicHidden(topic, false);
      } else if (id == R.id.btn_copyLink) {
        copyTopicLink(topic);
      } else if (id == R.id.btn_notifications) {
        showTopicMuteOptions(topic);
      } else if (id == R.id.btn_editTopic) {
        editTopic(topic);
      } else if (id == R.id.btn_editTopicIcon) {
        showTopicIconPicker(topic);
      } else if (id == R.id.btn_deleteTopic) {
        deleteTopic(topic);
      }
      return true;
    });
  }

  private void toggleTopicPinned (TdApi.ForumTopic topic, boolean pinned) {
    tdlib.client().send(new TdApi.ToggleForumTopicIsPinned(topic.info.chatId, topic.info.forumTopicId, pinned), result -> {
      if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
        UI.post(() -> UI.showError(result));
      }
    });
  }

  private void toggleTopicClosed (TdApi.ForumTopic topic, boolean closed) {
    tdlib.client().send(new TdApi.ToggleForumTopicIsClosed(topic.info.chatId, topic.info.forumTopicId, closed), result -> {
      if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
        UI.post(() -> UI.showError(result));
      }
    });
  }

  // Hide/unhide the General forum topic (#853). Only valid for the General topic;
  // requires canManageTopics admin right (gated at the call site). The local state
  // is refreshed via the onForumTopicInfoChanged listener.
  private void toggleGeneralTopicHidden (TdApi.ForumTopic topic, boolean isHidden) {
    tdlib.client().send(new TdApi.ToggleGeneralForumTopicIsHidden(topic.info.chatId, isHidden), result -> {
      if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
        UI.post(() -> UI.showError(result));
      }
    });
  }

  // Resolve and copy an HTTPS link to the topic (#853). GetForumTopicLink is an
  // offline method returning a MessageLink; mirror the copy-link idiom used
  // elsewhere (UI.copyText(link, R.string.CopiedLink)).
  private void copyTopicLink (TdApi.ForumTopic topic) {
    tdlib.client().send(new TdApi.GetForumTopicLink(topic.info.chatId, topic.info.forumTopicId), result -> {
      UI.post(() -> {
        if (isDestroyed()) return;
        if (result.getConstructor() == TdApi.MessageLink.CONSTRUCTOR) {
          UI.copyText(((TdApi.MessageLink) result).link, R.string.CopiedLink);
        } else if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.showError(result);
        }
      });
    });
  }

  private void editTopic (TdApi.ForumTopic topic) {
    openInputAlert(
      Lang.getString(R.string.EditTopic),
      Lang.getString(R.string.TopicNameHint),
      R.string.Done,
      R.string.Cancel,
      topic.info.name,
      (inputView, result) -> {
        String newName = result.trim();
        if (newName.isEmpty()) {
          inputView.setInErrorState(true);
          return false;
        }
        if (newName.length() > 128) {
          inputView.setInErrorState(true);
          return false;
        }
        // Edit the topic with new name, keep existing icon
        tdlib.client().send(new TdApi.EditForumTopic(
          topic.info.chatId,
          topic.info.forumTopicId,
          newName,
          false, // editIconCustomEmoji
          0 // iconCustomEmojiId (not changing)
        ), result1 -> {
          UI.post(() -> {
            if (result1.getConstructor() == TdApi.Ok.CONSTRUCTOR) {
              // Topic edited successfully, will be updated via listener
            } else if (result1.getConstructor() == TdApi.Error.CONSTRUCTOR) {
              UI.showError(result1);
            }
          });
        });
        return true;
      },
      true
    );
  }

  private void showTopicIconPicker (TdApi.ForumTopic topic) {
    // First, load available default topic icons from TDLib
    tdlib.client().send(new TdApi.GetForumTopicDefaultIcons(), result -> {
      UI.post(() -> {
        if (result.getConstructor() == TdApi.Stickers.CONSTRUCTOR) {
          TdApi.Stickers stickers = (TdApi.Stickers) result;
          showTopicIconPickerWithStickers(topic, stickers.stickers);
        } else if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.showError(result);
        }
      });
    });
  }

  private void showTopicIconPickerWithStickers (TdApi.ForumTopic topic, TdApi.Sticker[] stickers) {
    // Build options list
    // First option: Reset to colored circle (if topic has custom emoji)
    boolean hasCustomEmoji = topic.info.icon != null && topic.info.icon.customEmojiId != 0;

    IntList ids = new IntList(15);
    ArrayList<String> strings = new ArrayList<>();
    IntList iconsList = new IntList(15);

    if (hasCustomEmoji) {
      ids.append(R.id.btn_resetIcon);
      strings.add(Lang.getString(R.string.ResetTopicIcon));
      iconsList.append(R.drawable.baseline_undo_24);
    }

    // Add sticker options (limit to reasonable number)
    int maxStickers = Math.min(stickers.length, 12);
    for (int i = 0; i < maxStickers; i++) {
      ids.append(R.id.btn_stickerIcon0 + i);
      // Use emoji as label if available
      strings.add(stickers[i].emoji != null ? stickers[i].emoji : "Icon " + (i + 1));
      iconsList.append(0); // No drawable icon, uses text
    }

    showOptions(
      Lang.getString(R.string.ChangeTopicIcon),
      ids.get(),
      strings.toArray(new String[0]),
      null,
      iconsList.get(),
      (itemView, id) -> {
        if (id == R.id.btn_resetIcon) {
          // Reset to colored circle
          setTopicIcon(topic, 0);
        } else {
          // Set custom emoji icon
          int stickerIndex = id - R.id.btn_stickerIcon0;
          if (stickerIndex >= 0 && stickerIndex < stickers.length) {
            // The sticker id is the custom emoji identifier for custom emoji stickers
            setTopicIcon(topic, stickers[stickerIndex].id);
          }
        }
        return true;
      }
    );
  }

  private void setTopicIcon (TdApi.ForumTopic topic, long customEmojiId) {
    tdlib.client().send(new TdApi.EditForumTopic(
      topic.info.chatId,
      topic.info.forumTopicId,
      topic.info.name,
      true, // editIconCustomEmoji
      customEmojiId // 0 = reset to colored circle, non-zero = custom emoji
    ), result -> {
      UI.post(() -> {
        if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.showError(result);
        }
      });
    });
  }

  private void deleteTopic (TdApi.ForumTopic topic) {
    showConfirm(Lang.getStringBold(R.string.DeleteTopicConfirm, topic.info.name), Lang.getString(R.string.Delete), R.drawable.baseline_delete_24, OptionColor.RED, () -> {
      tdlib.client().send(new TdApi.DeleteForumTopic(topic.info.chatId, topic.info.forumTopicId), result -> {
        if (result.getConstructor() == TdApi.Ok.CONSTRUCTOR) {
          // Evict from the global forum cache so the topic can't resurrect from
          // instant-display or mute checks (F6).
          tdlib.removeCachedForumTopic(topic.info.chatId, topic.info.forumTopicId);
          // Remove from local lists immediately
          UI.post(() -> {
            if (isDestroyed()) return;
            int index = indexOfTopic(topics, topic.info.forumTopicId);
            if (index != -1) {
              topics.remove(index);
              adapter.topicRemoved(index);
              updateEmptyView();
            }
            int allIndex = indexOfTopic(allTopics, topic.info.forumTopicId);
            if (allIndex != -1) {
              allTopics.remove(allIndex);
            }
          });
        } else if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.post(() -> UI.showError(result));
        }
      });
    });
  }

  private void showTopicFilterOptions () {
    // Use all topics from allTopics list
    if (allTopics == null || allTopics.isEmpty()) {
      return; // No topics to filter by
    }

    List<TdApi.ForumTopic> availableTopics = allTopics;

    // Track current selections - start with all topics if no filter, or current filter
    final java.util.Set<Long> currentSelections = new java.util.HashSet<>();
    if (selectedFilterTopicIds.isEmpty()) {
      // No filter = all topics selected
      for (TdApi.ForumTopic topic : availableTopics) {
        long topicId = topic.info.forumTopicId;
        currentSelections.add(topicId);
      }
    } else {
      currentSelections.addAll(selectedFilterTopicIds);
    }

    // Build checkbox items for multi-select
    List<ListItem> items = new ArrayList<>(availableTopics.size() + 2);
    items.add(new ListItem(ListItem.TYPE_PADDING).setHeight(Screen.dp(12f)).setBoolValue(true));

    // Add each topic as a checkbox option with topic icon
    for (TdApi.ForumTopic topic : availableTopics) {
      long topicId = topic.info.forumTopicId;
      boolean isSelected = currentSelections.contains(topicId);
      // Use TopicIconModifier to draw the actual topic icon (colored circle or custom emoji)
      TopicIconModifier iconModifier = new TopicIconModifier(tdlib, topic.info.icon);
      // Icon is drawn on the left by the modifier, add padding for icon space
      String displayName = "        " + topic.info.name;
      items.add(new ListItem(
        ListItem.TYPE_CHECKBOX_OPTION,
        (int) topicId, // id
        0, // icon
        displayName, // string with space prefix for icon
        (int) topicId, // checkId (same as id for multi-select)
        isSelected
      ).setLongValue(topicId).setDrawModifier(iconModifier));
    }

    items.add(new ListItem(ListItem.TYPE_PADDING).setHeight(Screen.dp(12f)).setBoolValue(true));

    final int totalTopicCount = availableTopics.size();

    SettingsWrapBuilder b = new SettingsWrapBuilder(R.id.btn_filterTopic)
      .addHeaderItem(Lang.getString(R.string.FilterByTopic))
      .setRawItems(items)
      .setSaveStr(Lang.getString(R.string.Done))
      .setNeedSeparators(false)
      .setSettingProcessor((item, view, isUpdate) -> {
        // Apply the DrawModifier to render topic icons
        view.setDrawModifier(item.getDrawModifier());
      })
      .setOnSettingItemClick((view, settingsId, item, doneButton, settingsAdapter, window) -> {
        // Update our tracked selections when checkbox is toggled
        if (item.getViewType() == ListItem.TYPE_CHECKBOX_OPTION) {
          long topicId = item.getLongValue();
          if (currentSelections.contains(topicId)) {
            currentSelections.remove(topicId);
          } else {
            currentSelections.add(topicId);
          }
        }
      })
      .setIntDelegate((id, result) -> {
        // Use our tracked selections instead of the result array
        if (currentSelections.size() == totalTopicCount) {
          // All selected = no filter
          applyTopicFilter(new java.util.HashSet<>());
        } else {
          applyTopicFilter(new java.util.HashSet<>(currentSelections));
        }
      });

    showSettings(b);
  }

  private void applyTopicFilter (java.util.Set<Long> topicIds) {
    applyTopicFilter(topicIds, false);
  }

  private void applyTopicFilter (java.util.Set<Long> topicIds, boolean isAutoRetry) {
    selectedFilterTopicIds = topicIds;

    // Reset retry counter on manual filter change
    if (!isAutoRetry) {
      filterAutoRetryCount = 0;
    }

    // Update FAB appearance based on filter state
    if (filterTopicButton != null) {
      if (!topicIds.isEmpty()) {
        // Filter is active - use accent color
        filterTopicButton.init(R.drawable.baseline_tune_24, 56f, 4f, ColorId.circleButtonActive, ColorId.circleButtonActiveIcon);
      } else {
        // No filter - regular color
        filterTopicButton.init(R.drawable.baseline_tune_24, 56f, 4f, ColorId.circleButtonRegular, ColorId.circleButtonRegularIcon);
      }
    }

    if (topicIds.isEmpty()) {
      // Show all results
      messageSearchResults.clear();
      messageSearchResults.addAll(unfilteredMessageResults);
    } else {
      // Filter to only show messages from selected topics
      messageSearchResults.clear();
      for (TopicMessageSearchResult result : unfilteredMessageResults) {
        long topicId = result.topic.info.forumTopicId; // Cast int to long for Set<Long> contains check
        if (topicIds.contains(topicId)) {
          messageSearchResults.add(result);
        }
      }
    }

    // Auto-retry: if filtered results are empty but more messages available, load more
    if (messageSearchResults.isEmpty() && !topicIds.isEmpty() && canLoadMoreMessages && filterAutoRetryCount < MAX_AUTO_RETRY) {
      filterAutoRetryCount++;
      pendingFilterTopicIds = new java.util.HashSet<>(topicIds);

      // Show "searching deeper" message
      emptyView.setVisibility(View.VISIBLE);
      emptyView.showInfo(Lang.getString(R.string.ForumSearching));

      // Load more pages
      loadMoreMessages();
      return;
    }

    // Clear pending filter
    pendingFilterTopicIds = null;

    adapter.setSearchResults(searchTopicResults, messageSearchResults, currentSearchQuery);
    updateEmptyViewForSearch();
  }

  private void showTopicMuteOptions (TdApi.ForumTopic topic) {
    boolean isMuted = topic.notificationSettings != null && topic.notificationSettings.muteFor > 0;

    IntList ids = new IntList(5);
    IntList icons = new IntList(5);
    ArrayList<String> strings = new ArrayList<>();

    if (isMuted) {
      // Currently muted - show unmute option
      ids.append(R.id.btn_menu_enable);
      icons.append(R.drawable.baseline_notifications_24);
      strings.add(Lang.getString(R.string.EnableNotifications));
    } else {
      // Currently unmuted - show mute options
      ids.append(R.id.btn_menu_1hour);
      icons.append(R.drawable.baseline_notifications_paused_24);
      strings.add(Lang.plural(R.string.MuteForXHours, 1));

      ids.append(R.id.btn_menu_8hours);
      icons.append(R.drawable.baseline_notifications_paused_24);
      strings.add(Lang.plural(R.string.MuteForXHours, 8));

      ids.append(R.id.btn_menu_2days);
      icons.append(R.drawable.baseline_notifications_paused_24);
      strings.add(Lang.plural(R.string.MuteForXDays, 2));

      ids.append(R.id.btn_menu_disable);
      icons.append(R.drawable.baseline_notifications_off_24);
      strings.add(Lang.getString(R.string.MuteForever));
    }

    showOptions(topic.info.name, ids.get(), strings.toArray(new String[0]), null, icons.get(), (itemView, id) -> {
      int muteFor = 0;
      if (id == R.id.btn_menu_enable) {
        muteFor = 0; // Unmute
      } else if (id == R.id.btn_menu_1hour) {
        muteFor = (int) java.util.concurrent.TimeUnit.HOURS.toSeconds(1);
      } else if (id == R.id.btn_menu_8hours) {
        muteFor = (int) java.util.concurrent.TimeUnit.HOURS.toSeconds(8);
      } else if (id == R.id.btn_menu_2days) {
        muteFor = (int) java.util.concurrent.TimeUnit.DAYS.toSeconds(2);
      } else if (id == R.id.btn_menu_disable) {
        muteFor = Integer.MAX_VALUE; // Mute forever
      }
      setForumTopicMuteFor(topic, muteFor);
      return true;
    });
  }

  private void setForumTopicMuteFor (TdApi.ForumTopic topic, int muteFor) {
    TdApi.ChatNotificationSettings settings = new TdApi.ChatNotificationSettings();
    settings.useDefaultMuteFor = (muteFor == 0);
    settings.muteFor = muteFor;
    settings.useDefaultSound = true;
    settings.useDefaultShowPreview = true;
    settings.useDefaultMuteStories = true;
    settings.useDefaultStorySound = true;
    settings.useDefaultDisablePinnedMessageNotifications = true;
    settings.useDefaultDisableMentionNotifications = true;

    tdlib.client().send(new TdApi.SetForumTopicNotificationSettings(
      topic.info.chatId,
      topic.info.forumTopicId,
      settings
    ), result -> {
      UI.post(() -> {
        if (result.getConstructor() == TdApi.Ok.CONSTRUCTOR) {
          // Update local state and refresh UI
          if (topic.notificationSettings == null) {
            topic.notificationSettings = new TdApi.ChatNotificationSettings();
          }
          topic.notificationSettings.muteFor = muteFor;
          topic.notificationSettings.useDefaultMuteFor = (muteFor == 0);
          // Refresh the topic in the list
          for (int i = 0; i < topics.size(); i++) {
            if (topics.get(i).info.forumTopicId == topic.info.forumTopicId) {
              adapter.topicChanged(i);
              break;
            }
          }
        } else if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.showError(result);
        }
      });
    });
  }

  private void showCreateTopicDialog () {
    openInputAlert(
      Lang.getString(R.string.NewTopic),
      Lang.getString(R.string.TopicNameHint),
      R.string.Done,
      R.string.Cancel,
      null,
      (inputView, result) -> {
        String name = result.trim();
        if (name.isEmpty()) {
          inputView.setInErrorState(true);
          return false;
        }
        if (name.length() > 128) {
          inputView.setInErrorState(true);
          return false;
        }
        createTopic(name);
        return true;
      },
      true
    );
  }

  private void createTopic (String name) {
    // Standard topic colors from Telegram
    int[] topicColors = {
      0x6FB9F0, // Blue
      0xFFD67E, // Yellow
      0xCB86DB, // Purple
      0x8EEE98, // Green
      0xFF93B2, // Pink
      0xFB6F5F  // Red
    };
    // Pick a random color
    int color = topicColors[(int) (Math.random() * topicColors.length)];

    TdApi.ForumTopicIcon icon = new TdApi.ForumTopicIcon(color, 0);

    tdlib.client().send(new TdApi.CreateForumTopic(chatId, name, false, icon), result -> {
      UI.post(() -> {
        if (result.getConstructor() == TdApi.ForumTopicInfo.CONSTRUCTOR) {
          TdApi.ForumTopicInfo info = (TdApi.ForumTopicInfo) result;
          // Reload topics to show the new one
          loadTopics();
        } else if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
          UI.showError(result);
        }
      });
    });
  }

  // ChatListener (ForumTopicInfoListener) implementation
  @Override
  public void onForumTopicInfoChanged (TdApi.ForumTopicInfo info) {
    if (info.chatId != chatId) return;
    UI.post(() -> {
      if (isDestroyed() || topics == null) return;
      for (int i = 0; i < topics.size(); i++) {
        if (topics.get(i).info.forumTopicId == info.forumTopicId) {
          topics.get(i).info = info;
          adapter.topicChanged(i);
          break;
        }
      }
    });
  }

  @Override
  public void onForumTopicUpdated (long chatId, long messageThreadId, boolean isPinned, long lastReadInboxMessageId, long lastReadOutboxMessageId, int unreadMentionCount, int unreadReactionCount, TdApi.ChatNotificationSettings notificationSettings, TdApi.DraftMessage draftMessage) {
    if (chatId != this.chatId) return;

    // The lists are owned by the UI thread; inspect and mutate them only there
    UI.post(() -> {
    if (isDestroyed() || topics == null) return;

    // Find if read state changed - if so, we need to fetch fresh unread count
    boolean needFetchUnreadCount = false;
    int topicIndex = -1;
    for (int i = 0; i < topics.size(); i++) {
      TdApi.ForumTopic topic = topics.get(i);
      if (topic.info.forumTopicId == messageThreadId) {
        topicIndex = i;
        if (topic.lastReadInboxMessageId != lastReadInboxMessageId) {
          needFetchUnreadCount = true;
        }
        break;
      }
    }

    if (topicIndex < 0) return; // Topic not found in list

    final int foundIndex = topicIndex;
    // Capture the draft from callback - it may be more recent than server data
    final TdApi.DraftMessage callbackDraft = draftMessage;

    if (needFetchUnreadCount) {
      // Fetch fresh topic info to get accurate unread count
      tdlib.client().send(new TdApi.GetForumTopic(chatId, (int) messageThreadId), result -> {
        if (result.getConstructor() == TdApi.ForumTopic.CONSTRUCTOR) {
          TdApi.ForumTopic freshTopic = (TdApi.ForumTopic) result;
          // Always use draft from callback - it's more recent than fetched server data
          // (callbackDraft can be null if draft was cleared, which we should respect)
          freshTopic.draftMessage = callbackDraft;
          // Update Tdlib cache so chat list badge updates correctly
          tdlib.updateForumTopicUnreadCount(chatId, (int) messageThreadId, freshTopic.unreadCount);
          UI.post(() -> {
            if (isDestroyed()) return;
            if (topics != null && foundIndex < topics.size() &&
                topics.get(foundIndex).info.forumTopicId == messageThreadId) {
              // freshTopic may carry a different isPinned than the row it replaces;
              // re-sort + full notify when it flips so the pinned prefix stays
              // contiguous (see pinnedTopicCount()).
              boolean pinnedChanged = topics.get(foundIndex).isPinned != freshTopic.isPinned;
              topics.set(foundIndex, freshTopic);
              // Also update in allTopics if present
              if (allTopics != null) {
                for (int i = 0; i < allTopics.size(); i++) {
                  if (allTopics.get(i).info.forumTopicId == messageThreadId) {
                    allTopics.set(i, freshTopic);
                    break;
                  }
                }
              }
              if (pinnedChanged) {
                resortTopics();
                if (allTopics != null) {
                  resortTopicList(allTopics);
                }
                if (adapter != null) {
                  adapter.refreshTopics(topics);
                }
              } else if (adapter != null) {
                adapter.topicChanged(foundIndex);
              }
            }
          });
        }
      });
    } else {
      // Just update local state without fetching
      UI.post(() -> {
        if (isDestroyed() || topics == null || foundIndex >= topics.size()) return;
        TdApi.ForumTopic topic = topics.get(foundIndex);
        if (topic.info.forumTopicId != messageThreadId) return;

        // A change to isPinned can move the topic in/out of the pinned prefix that
        // pinnedTopicCount()/movePinnedTopic()/sendPinnedTopicsOrder() rely on, so
        // re-sort and do a full notify when it flips (rather than a single
        // notifyItemChanged that would leave the prefix non-contiguous).
        boolean pinnedChanged = topic.isPinned != isPinned;

        topic.isPinned = isPinned;
        topic.lastReadInboxMessageId = lastReadInboxMessageId;
        topic.lastReadOutboxMessageId = lastReadOutboxMessageId;
        topic.unreadMentionCount = unreadMentionCount;
        topic.unreadReactionCount = unreadReactionCount;
        if (notificationSettings != null) {
          topic.notificationSettings = notificationSettings;
        }
        // Update draft message - this is topic-scoped
        topic.draftMessage = draftMessage;

        // Also update in allTopics if present
        if (allTopics != null) {
          for (TdApi.ForumTopic allTopic : allTopics) {
            if (allTopic.info.forumTopicId == messageThreadId) {
              allTopic.isPinned = isPinned;
              allTopic.lastReadInboxMessageId = lastReadInboxMessageId;
              allTopic.lastReadOutboxMessageId = lastReadOutboxMessageId;
              allTopic.unreadMentionCount = unreadMentionCount;
              allTopic.unreadReactionCount = unreadReactionCount;
              if (notificationSettings != null) {
                allTopic.notificationSettings = notificationSettings;
              }
              allTopic.draftMessage = draftMessage;
              break;
            }
          }
        }

        if (pinnedChanged) {
          resortTopics();
          if (allTopics != null) {
            resortTopicList(allTopics);
          }
          if (adapter != null) {
            adapter.refreshTopics(topics);
          }
        } else if (adapter != null) {
          adapter.topicChanged(foundIndex);
        }
      });
    }
    });
  }

  @Override
  public void onForumTopicFullyUpdated (long chatId, TdApi.ForumTopic freshTopic) {
    if (chatId != this.chatId || topics == null || freshTopic == null) return;

    UI.post(() -> {
      if (isDestroyed() || topics == null) {
        return;
      }
      for (int i = 0; i < topics.size(); i++) {
        if (topics.get(i).info.forumTopicId == freshTopic.info.forumTopicId) {
          topics.set(i, freshTopic);
          if (adapter != null) {
            adapter.topicChanged(i);
          }
          break;
        }
      }
      // Also update in allTopics if present
      if (allTopics != null) {
        for (int i = 0; i < allTopics.size(); i++) {
          if (allTopics.get(i).info.forumTopicId == freshTopic.info.forumTopicId) {
            allTopics.set(i, freshTopic);
            break;
          }
        }
      }
    });
  }

  // Permission checks for topic actions
  private boolean canCreateTopics () {
    TdApi.ChatMemberStatus status = tdlib.chatStatus(chatId);
    if (status == null) return false;

    switch (status.getConstructor()) {
      case TdApi.ChatMemberStatusCreator.CONSTRUCTOR:
        return true;
      case TdApi.ChatMemberStatusAdministrator.CONSTRUCTOR:
        return ((TdApi.ChatMemberStatusAdministrator) status).rights.canManageTopics;
      case TdApi.ChatMemberStatusMember.CONSTRUCTOR:
      case TdApi.ChatMemberStatusRestricted.CONSTRUCTOR:
        // Check chat-level permissions
        return chat != null && chat.permissions != null && chat.permissions.canCreateTopics;
      default:
        return false;
    }
  }

  private boolean canManageTopics () {
    TdApi.ChatMemberStatus status = tdlib.chatStatus(chatId);
    if (status == null) return false;

    switch (status.getConstructor()) {
      case TdApi.ChatMemberStatusCreator.CONSTRUCTOR:
        return true;
      case TdApi.ChatMemberStatusAdministrator.CONSTRUCTOR:
        return ((TdApi.ChatMemberStatusAdministrator) status).rights.canManageTopics;
      default:
        return false;
    }
  }

  // ---- Pinned topic drag-reorder (#845) ----

  // Pinned topics form a contiguous prefix of `topics` (see resortTopics()).
  private int pinnedTopicCount () {
    if (topics == null) return 0;
    int count = 0;
    for (TdApi.ForumTopic topic : topics) {
      if (topic.isPinned) {
        count++;
      } else {
        break;
      }
    }
    return count;
  }

  // True when the topic at `position` is a pinned topic the admin may reorder.
  private boolean canReorderPinnedTopicAt (int position) {
    if (!canManageTopics() || adapter == null || adapter.isMessageSearchMode) {
      return false;
    }
    int pinnedCount = pinnedTopicCount();
    // Need at least two pinned topics for reordering to make sense.
    return pinnedCount > 1 && position >= 0 && position < pinnedCount;
  }

  // Collects the current visual order of pinned topic ids and pushes it to TDLib.
  private void sendPinnedTopicsOrder () {
    int pinnedCount = pinnedTopicCount();
    if (pinnedCount == 0) return;
    int[] orderedTopicIds = new int[pinnedCount];
    for (int i = 0; i < pinnedCount; i++) {
      orderedTopicIds[i] = topics.get(i).info.forumTopicId;
    }
    tdlib.client().send(new TdApi.SetPinnedForumTopics(chatId, orderedTopicIds), result -> {
      if (result.getConstructor() == TdApi.Error.CONSTRUCTOR) {
        UI.post(() -> {
          if (isDestroyed()) return;
          UI.showError(result);
          // The server rejected the order; reload to restore the authoritative state.
          isLoading = false;
          loadTopics();
        });
      }
    });
  }

  // Reorders a pinned topic within the pinned prefix, keeping `topics` and
  // `allTopics` consistent. Returns true if a move was applied.
  private boolean movePinnedTopic (int fromPosition, int toPosition) {
    int pinnedCount = pinnedTopicCount();
    if (fromPosition < 0 || toPosition < 0 ||
        fromPosition >= pinnedCount || toPosition >= pinnedCount ||
        fromPosition == toPosition) {
      return false;
    }
    TdApi.ForumTopic moved = topics.remove(fromPosition);
    topics.add(toPosition, moved);
    // Mirror the new order into allTopics so leaving/re-entering search keeps it.
    if (allTopics != null) {
      int allFrom = indexOfTopic(allTopics, moved.info.forumTopicId);
      if (allFrom != -1) {
        allTopics.remove(allFrom);
        int allTo = Math.min(toPosition, allTopics.size());
        allTopics.add(allTo, moved);
      }
    }
    return true;
  }

  // Explicitly enters drag-reorder for the pinned topic chosen from the options
  // menu. Long-press can't start the drag itself (it opens the options menu, see
  // isLongPressDragEnabled), so this is the affordance that makes reorder reachable.
  private void startPinnedReorder (TdApi.ForumTopic topic) {
    if (isDestroyed() || recyclerView == null || pinReorderTouchHelper == null) {
      return;
    }
    int position = indexOfTopic(topics, topic.info.forumTopicId);
    if (!canReorderPinnedTopicAt(position)) {
      return;
    }
    // The options popup is still dismissing; defer so the RecyclerView owns touch
    // again and the target row is laid out before we grab its view holder.
    final int targetPosition = position;
    UI.post(() -> {
      if (isDestroyed() || recyclerView == null || pinReorderTouchHelper == null) {
        return;
      }
      // Re-validate: the list may have changed while the popup was closing.
      if (!canReorderPinnedTopicAt(targetPosition)) {
        return;
      }
      RecyclerView.ViewHolder viewHolder = recyclerView.findViewHolderForAdapterPosition(targetPosition);
      if (viewHolder == null) {
        return;
      }
      pinReorderTouchHelper.startDrag(viewHolder);
      context()
        .tooltipManager()
        .builder(viewHolder.itemView)
        .controller(this)
        .show(tdlib, Lang.getString(R.string.HoldAndDragToReorder))
        .hideDelayed();
    });
  }

  private class PinReorderCallback extends ItemTouchHelper.Callback {
    private int dragFrom = -1;
    private int dragTo = -1;

    @Override
    public boolean isLongPressDragEnabled () {
      // Long-press is reserved for the per-topic options menu (showTopicOptions),
      // so we must NOT let ItemTouchHelper hijack the long-press to start a drag
      // (it would cannibalize Unpin/Close/Edit/… for admins, see #845 regression).
      // Reorder is instead started explicitly from the "Reorder" menu entry via
      // pinReorderTouchHelper.startDrag(); getMovementFlags() still gates which
      // rows may be dragged.
      return false;
    }

    @Override
    public boolean isItemViewSwipeEnabled () {
      return false; // Drag only — no swipe.
    }

    @Override
    public int getMovementFlags (@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
      if (!canReorderPinnedTopicAt(viewHolder.getBindingAdapterPosition())) {
        return 0;
      }
      return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
    }

    @Override
    public boolean canDropOver (@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder current, @NonNull RecyclerView.ViewHolder target) {
      // Confine drops to the pinned section.
      int pinnedCount = pinnedTopicCount();
      int targetPosition = target.getBindingAdapterPosition();
      return targetPosition >= 0 && targetPosition < pinnedCount;
    }

    @Override
    public boolean onMove (@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder, @NonNull RecyclerView.ViewHolder target) {
      int fromPosition = viewHolder.getBindingAdapterPosition();
      int toPosition = target.getBindingAdapterPosition();
      if (movePinnedTopic(fromPosition, toPosition)) {
        if (dragFrom == -1) {
          dragFrom = fromPosition;
        }
        dragTo = toPosition;
        adapter.topicMoved(fromPosition, toPosition);
        return true;
      }
      return false;
    }

    @Override
    public void onSwiped (@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
      // No-op: swipe is disabled.
    }

    @Override
    public void clearView (@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
      super.clearView(recyclerView, viewHolder);
      if (dragFrom != -1 && dragTo != -1 && dragFrom != dragTo) {
        if (!isDestroyed()) {
          sendPinnedTopicsOrder();
          tdlib.updateForumTopicsCache(chatId, topics);
        }
      }
      dragFrom = dragTo = -1;
    }
  }

  // TdlibCache.SupergroupDataChangeListener implementation
  @Override
  public void onSupergroupUpdated (TdApi.Supergroup supergroup) {
    tdlib.ui().post(() -> {
      if (ChatId.toSupergroupId(chatId) == supergroup.id) {
        // Check if forum mode was disabled externally or tabs layout changed
        if (!supergroup.isForum && chat != null) {
          // Forum mode was disabled - navigate to regular chat view
          navigateBack();
          tdlib.ui().post(() -> {
            if (!isDestroyed()) {
              tdlib.ui().openChat(this, chat.id, new TdlibUi.ChatOpenParameters().keepStack());
            }
          });
        } else if (supergroup.isForum && supergroup.hasForumTabs && chat != null) {
          // Tabs layout was enabled - switch to tabs controller
          navigateBack();
          tdlib.ui().post(() -> {
            if (!isDestroyed()) {
              tdlib.ui().openChat(this, chat.id, new TdlibUi.ChatOpenParameters().keepStack());
            }
          });
        }
      }
    });
  }

  @Override
  public void onSupergroupFullUpdated (long supergroupId, TdApi.SupergroupFullInfo newSupergroupFull) {
    // Not used
  }

  // MessageListener implementation
  @Override
  public void onNewMessage (TdApi.Message message) {
    if (message.chatId != chatId) return;

    // Get topic ID from message
    int topicId = 0;
    if (message.topicId != null && message.topicId instanceof TdApi.MessageTopicForum) {
      topicId = ((TdApi.MessageTopicForum) message.topicId).forumTopicId;
    }
    if (topicId == 0) return;

    final int finalTopicId = topicId;

    UI.post(() -> {
      if (isDestroyed() || topics == null) return;

      // Find the topic
      int foundIndex = -1;
      TdApi.ForumTopic foundTopic = null;
      for (int i = 0; i < topics.size(); i++) {
        if (topics.get(i).info.forumTopicId == finalTopicId) {
          foundIndex = i;
          foundTopic = topics.get(i);
          break;
        }
      }

      if (foundTopic == null) {
        // Topic not in list - might be a new topic, refresh
        isLoading = false; // Reset loading flag to allow refresh
        loadTopics();
        return;
      }

      // Only advance when the message is actually newer, so a duplicate
      // onNewMessage / onMessageSendSucceeded echo for the same id can't
      // regress the preview or double-count unread.
      boolean isNewer = foundTopic.lastMessage == null || message.id > foundTopic.lastMessage.id;
      if (isNewer) {
        // Update lastMessage
        foundTopic.lastMessage = message;
        advanceTopicOrder(foundTopic, message);

        // If message is unread, increment unread count
        if (!message.isOutgoing && message.id > foundTopic.lastReadInboxMessageId) {
          foundTopic.unreadCount++;
        }
      }

      // Also update in allTopics
      if (allTopics != null) {
        for (TdApi.ForumTopic topic : allTopics) {
          if (topic.info.forumTopicId == finalTopicId) {
            if (topic.lastMessage == null || message.id > topic.lastMessage.id) {
              topic.lastMessage = message;
              advanceTopicOrder(topic, message);
              if (!message.isOutgoing && message.id > topic.lastReadInboxMessageId) {
                topic.unreadCount++;
              }
            }
            break;
          }
        }
        resortTopicList(allTopics);
      }

      // Resort topics: pinned first, then by order
      resortTopics();

      // Update cache
      tdlib.updateForumTopicsCache(chatId, topics);

      // Find new position and notify adapter
      int newIndex = -1;
      for (int i = 0; i < topics.size(); i++) {
        if (topics.get(i).info.forumTopicId == finalTopicId) {
          newIndex = i;
          break;
        }
      }

      if (adapter != null) {
        if (foundIndex == newIndex) {
          adapter.topicChanged(newIndex);
        } else {
          // Stable sort moved exactly this one row; animate it instead of resetting the list.
          adapter.topicMoved(foundIndex, newIndex);
          adapter.topicChanged(newIndex);
        }
      }
    });
  }

  @Override
  public void onMessageSendSucceeded (TdApi.Message message, long oldMessageId) {
    // When a message send succeeds, the message now has topicId populated
    // Re-route to onNewMessage to update the topic list
    onNewMessage(message);
  }

  @Override
  public void onMessageContentChanged (long chatId, long messageId, TdApi.MessageContent newContent) {
    if (chatId != this.chatId) return;

    UI.post(() -> {
      if (topics == null) return;

      // Find topic with this message as lastMessage
      for (int i = 0; i < topics.size(); i++) {
        TdApi.ForumTopic topic = topics.get(i);
        if (topic.lastMessage != null && topic.lastMessage.id == messageId) {
          topic.lastMessage.content = newContent;
          if (adapter != null) {
            adapter.topicChanged(i);
          }
          break;
        }
      }
    });
  }

  @Override
  public void onMessagesDeleted (long chatId, long[] messageIds) {
    if (chatId != this.chatId) return;

    UI.post(() -> {
      if (topics == null) return;

      // Check if any topic's lastMessage was deleted
      for (int i = 0; i < topics.size(); i++) {
        TdApi.ForumTopic topic = topics.get(i);
        if (topic.lastMessage != null) {
          for (long deletedId : messageIds) {
            if (topic.lastMessage.id == deletedId) {
              // Last message deleted - need to fetch fresh topic data
              final int topicIdInt = topic.info.forumTopicId;
              tdlib.client().send(new TdApi.GetForumTopic(chatId, topicIdInt), result -> {
                if (result.getConstructor() == TdApi.ForumTopic.CONSTRUCTOR) {
                  TdApi.ForumTopic freshTopic = (TdApi.ForumTopic) result;
                  UI.post(() -> {
                    for (int j = 0; j < topics.size(); j++) {
                      if (topics.get(j).info.forumTopicId == topicIdInt) {
                        topics.set(j, freshTopic);
                        if (adapter != null) {
                          adapter.topicChanged(j);
                        }
                        break;
                      }
                    }
                  });
                }
              });
              break;
            }
          }
        }
      }
    });
  }

  private void resortTopics () {
    resortTopicList(topics);
  }

  // updateForumTopic doesn't carry `order`, so a new message would otherwise leave the
  // topic where it was until the list is reloaded (#1103). Mirrors TDLib's
  // ForumTopic::get_forum_topic_order -> DialogDate::get_dialog_order:
  // (date << 32) + server message id. Never lowers the order (a newer draft may own it).
  private static void advanceTopicOrder (TdApi.ForumTopic topic, TdApi.Message message) {
    long order = ((long) message.date << 32) + (message.id >> 20);
    if (order > topic.order) {
      topic.order = order;
    }
  }

  private static void resortTopicList (List<TdApi.ForumTopic> topics) {
    if (topics == null || topics.size() < 2) return;

    // TDLib contract: topics are sorted by `order` in descending order. `order`
    // already folds in pinned state, last-message date AND draft date, so it is
    // the single source of truth — using lastMessage.date for non-pinned topics
    // ignored draft-date influence and mis-ordered topics with a newer draft but
    // older last message (F7). Date is only a tiebreak when orders are equal.
    java.util.Collections.sort(topics, (a, b) -> {
      // Pinned topics first (defensive grouping; pinned topics also carry a higher order).
      if (a.isPinned != b.isPinned) {
        return a.isPinned ? -1 : 1;
      }
      if (a.order != b.order) {
        return Long.compare(b.order, a.order); // Descending
      }
      // Stable tiebreak when orders are equal.
      int dateA = a.lastMessage != null ? a.lastMessage.date : 0;
      int dateB = b.lastMessage != null ? b.lastMessage.date : 0;
      return Integer.compare(dateB, dateA);
    });
  }

  // Message search result data class
  public static class TopicMessageSearchResult {
    public final TdApi.ForumTopic topic;
    public final TdApi.Message foundMessage;
    public final String highlightQuery;

    public TopicMessageSearchResult (TdApi.ForumTopic topic, TdApi.Message foundMessage, String query) {
      this.topic = topic;
      this.foundMessage = foundMessage;
      this.highlightQuery = query;
    }
  }

  // Inner adapter class
  private static class ForumTopicsAdapter extends RecyclerView.Adapter<ForumTopicViewHolder> {
    private static final int TYPE_ROW = 0, TYPE_HEADER = 1;

    private final ForumTopicsController controller;
    private List<TdApi.ForumTopic> topics = new ArrayList<>();
    // Search results: topics whose name matches, then matching messages, each under a header
    private List<TdApi.ForumTopic> searchTopics = new ArrayList<>();
    private List<TopicMessageSearchResult> messageSearchResults = new ArrayList<>();
    private boolean isMessageSearchMode = false;
    private String highlightQuery;

    ForumTopicsAdapter (ForumTopicsController controller) {
      this.controller = controller;
    }

    void setTopics (List<TdApi.ForumTopic> topics, @Nullable String highlightQuery) {
      this.topics = topics;
      this.highlightQuery = highlightQuery;
      this.isMessageSearchMode = false;
      notifyDataSetChanged();
    }

    /** A background refresh of the topic list: ignored while search results are on screen. */
    void refreshTopics (List<TdApi.ForumTopic> topics) {
      if (isMessageSearchMode) {
        this.topics = topics;
      } else {
        setTopics(topics, null);
      }
    }

    /** True when the adapter currently renders exactly this topics list instance (no search mode). */
    boolean isShowingTopics (List<TdApi.ForumTopic> topics) {
      return !isMessageSearchMode && this.topics == topics && highlightQuery == null;
    }

    void setSearchResults (List<TdApi.ForumTopic> foundTopics, List<TopicMessageSearchResult> foundMessages, @Nullable String highlightQuery) {
      this.searchTopics = foundTopics;
      this.messageSearchResults = foundMessages;
      this.highlightQuery = highlightQuery;
      this.isMessageSearchMode = true;
      notifyDataSetChanged();
    }

    /** The last {@code count} messages of the search results were just added. */
    void notifyMessagesInserted (int count) {
      if (!isMessageSearchMode) {
        return;
      }
      if (count >= messageSearchResults.size()) {
        // The "Messages" header appears together with the first rows
        notifyDataSetChanged();
      } else {
        notifyItemRangeInserted(getItemCount() - count, count);
      }
    }

    // Updates of the topic list address rows by their index in `topics`, which has
    // nothing to do with the rows on screen while search results are shown: applying
    // them there redrew wrong rows and could break RecyclerView's bookkeeping.
    // The list is rebound when search is left.

    void topicChanged (int index) {
      if (!isMessageSearchMode) {
        notifyItemChanged(index);
      }
    }

    void topicMoved (int fromIndex, int toIndex) {
      if (!isMessageSearchMode) {
        notifyItemMoved(fromIndex, toIndex);
      }
    }

    void topicRemoved (int index) {
      if (!isMessageSearchMode) {
        notifyItemRemoved(index);
      }
    }

    void topicsInserted (int index, int count) {
      if (!isMessageSearchMode) {
        notifyItemRangeInserted(index, count);
      }
    }

    private int topicsHeaderCount () {
      return searchTopics.isEmpty() ? 0 : 1;
    }

    private int messagesHeaderPosition () {
      return messageSearchResults.isEmpty() ? RecyclerView.NO_POSITION : topicsHeaderCount() + searchTopics.size();
    }

    @Override
    public int getItemViewType (int position) {
      if (isMessageSearchMode && ((position == 0 && !searchTopics.isEmpty()) || position == messagesHeaderPosition())) {
        return TYPE_HEADER;
      }
      return TYPE_ROW;
    }

    @NonNull
    @Override
    public ForumTopicViewHolder onCreateViewHolder (@NonNull ViewGroup parent, int viewType) {
      if (viewType == TYPE_HEADER) {
        android.widget.TextView header = new org.thunderdog.challegram.widget.NoScrollTextView(parent.getContext());
        header.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Screen.dp(36f)));
        header.setGravity(Gravity.CENTER_VERTICAL | Lang.gravity());
        header.setPadding(Screen.dp(16f), Screen.dp(8f), Screen.dp(16f), 0);
        header.setSingleLine(true);
        header.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f);
        header.setTypeface(org.thunderdog.challegram.tool.Fonts.getRobotoMedium());
        header.setTextColor(org.thunderdog.challegram.theme.Theme.getColor(ColorId.background_textLight));
        controller.addThemeTextColorListener(header, ColorId.background_textLight);
        return new ForumTopicViewHolder(header);
      }
      ForumTopicView view = new ForumTopicView(parent.getContext());
      view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Screen.dp(78f)));
      view.setOnClickListener(controller);
      view.setOnLongClickListener(controller);
      return new ForumTopicViewHolder(view);
    }

    @Override
    public void onBindViewHolder (@NonNull ForumTopicViewHolder holder, int position) {
      if (!isMessageSearchMode) {
        TdApi.ForumTopic topic = topics.get(position);
        holder.bind(controller.tdlib, topic, highlightQuery);
        return;
      }
      final int messagesHeader = messagesHeaderPosition();
      if (holder.getItemViewType() == TYPE_HEADER) {
        ((android.widget.TextView) holder.itemView).setText(Lang.getString(position == messagesHeader ? R.string.ForumSearchMessages : R.string.Topics));
      } else if (messagesHeader != RecyclerView.NO_POSITION && position > messagesHeader) {
        holder.bindMessageSearchResult(controller.tdlib, messageSearchResults.get(position - messagesHeader - 1));
      } else {
        holder.bind(controller.tdlib, searchTopics.get(position - topicsHeaderCount()), highlightQuery);
      }
    }

    @Override
    public void onViewAttachedToWindow (@NonNull ForumTopicViewHolder holder) {
      if (holder.itemView instanceof ForumTopicView) {
        ((ForumTopicView) holder.itemView).attach();
      }
    }

    @Override
    public void onViewDetachedFromWindow (@NonNull ForumTopicViewHolder holder) {
      if (holder.itemView instanceof ForumTopicView) {
        ((ForumTopicView) holder.itemView).detach();
      }
    }

    @Override
    public void onViewRecycled (@NonNull ForumTopicViewHolder holder) {
      if (holder.itemView instanceof ForumTopicView) {
        ((ForumTopicView) holder.itemView).destroy();
      }
    }

    @Override
    public int getItemCount () {
      if (!isMessageSearchMode) {
        return topics.size();
      }
      return topicsHeaderCount() + searchTopics.size() + (messageSearchResults.isEmpty() ? 0 : 1 + messageSearchResults.size());
    }
  }

  private static class ForumTopicViewHolder extends RecyclerView.ViewHolder {
    ForumTopicViewHolder (@NonNull View itemView) {
      super(itemView);
    }

    void bind (Tdlib tdlib, TdApi.ForumTopic topic, @Nullable String highlightQuery) {
      if (itemView instanceof ForumTopicView) {
        ((ForumTopicView) itemView).setTopic(tdlib, topic, highlightQuery);
        itemView.setTag(topic);
      }
    }

    void bindMessageSearchResult (Tdlib tdlib, TopicMessageSearchResult result) {
      if (itemView instanceof ForumTopicView) {
        ((ForumTopicView) itemView).setMessageSearchResult(tdlib, result.topic, result.foundMessage, result.highlightQuery);
        itemView.setTag(result);
      }
    }
  }
}
