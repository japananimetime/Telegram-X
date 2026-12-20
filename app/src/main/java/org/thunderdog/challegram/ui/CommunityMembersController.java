package org.thunderdog.challegram.ui;

import android.content.Context;
import android.view.View;

import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;
import org.thunderdog.challegram.R;
import org.thunderdog.challegram.core.Lang;
import org.thunderdog.challegram.data.DoubleTextWrapper;
import org.thunderdog.challegram.navigation.SettingsWrapBuilder;
import org.thunderdog.challegram.navigation.ViewController;
import org.thunderdog.challegram.telegram.Tdlib;
import org.thunderdog.challegram.telegram.TdlibCache;
import org.thunderdog.challegram.theme.ColorId;
import org.thunderdog.challegram.tool.UI;
import org.thunderdog.challegram.v.CustomRecyclerView;

import java.util.ArrayList;

import tgx.td.Td;

/**
 * Administrators or banned members of a community.
 */
public class CommunityMembersController extends RecyclerViewController<CommunityMembersController.Args> implements View.OnClickListener, TdlibCache.CommunityDataChangeListener {
  public static final int MODE_ADMINISTRATORS = 0, MODE_BANNED = 1;

  public static class Args {
    public final long communityId;
    public final int mode;

    public Args (long communityId, int mode) {
      this.communityId = communityId;
      this.mode = mode;
    }
  }

  private SettingsAdapter adapter;
  private @Nullable TdApi.CommunityAdministrator[] administrators;
  private @Nullable TdApi.CommunityBannedMember[] bannedMembers;
  private boolean isLoaded;

  public CommunityMembersController (Context context, Tdlib tdlib) {
    super(context, tdlib);
  }

  private long communityId () {
    return getArgumentsStrict().communityId;
  }

  private boolean isBannedMode () {
    return getArgumentsStrict().mode == MODE_BANNED;
  }

  @Override
  public int getId () {
    return R.id.controller_communityMembers;
  }

  @Override
  public CharSequence getName () {
    return Lang.getString(isBannedMode() ? R.string.CommunityBanned : R.string.CommunityAdministrators);
  }

  @Override
  protected void onCreateView (Context context, CustomRecyclerView recyclerView) {
    adapter = new SettingsAdapter(this);
    buildCells();
    recyclerView.setAdapter(adapter);
    tdlib.cache().subscribeToCommunityUpdates(communityId(), this);
    load();
  }

  @Override
  public void destroy () {
    super.destroy();
    tdlib.cache().unsubscribeFromCommunityUpdates(communityId(), this);
  }

  // The lists have no updates of their own: the counters in the full info change when they do

  @Override
  public void onCommunityFullUpdated (long id, TdApi.CommunityFullInfo community) {
    runOnUiThreadOptional(this::load);
  }

  private void load () {
    if (isBannedMode()) {
      // TODO: only the first 200 banned members are shown, there is no paging or search here yet
      tdlib.send(new TdApi.GetCommunityBannedMembers(communityId(), null, 0, 200), (members, error) -> runOnUiThreadOptional(() -> {
        if (error != null) {
          UI.showError(error);
        } else {
          bannedMembers = members.members;
        }
        isLoaded = true;
        buildCells();
      }));
    } else {
      tdlib.send(new TdApi.GetCommunityAdministrators(communityId()), (result, error) -> runOnUiThreadOptional(() -> {
        if (error != null) {
          UI.showError(error);
        } else {
          administrators = result.administrators;
        }
        isLoaded = true;
        buildCells();
      }));
    }
  }

  private void buildCells () {
    ArrayList<ListItem> items = new ArrayList<>();
    items.add(new ListItem(ListItem.TYPE_EMPTY_OFFSET_SMALL));
    if (!isLoaded) {
      items.add(new ListItem(ListItem.TYPE_PROGRESS));
      adapter.setItems(items, false);
      return;
    }
    ArrayList<ListItem> rows = new ArrayList<>();
    if (isBannedMode()) {
      if (bannedMembers != null) {
        for (TdApi.CommunityBannedMember member : bannedMembers) {
          DoubleTextWrapper wrapper;
          final long senderId = Td.getSenderId(member.memberId);
          if (member.memberId.getConstructor() == TdApi.MessageSenderUser.CONSTRUCTOR) {
            wrapper = new DoubleTextWrapper(tdlib, senderId, false);
          } else {
            TdApi.Chat chat = tdlib.chat(senderId);
            if (chat == null) {
              continue;
            }
            wrapper = new DoubleTextWrapper(tdlib, chat, false, false);
          }
          wrapper.setForcedSubtitle(Lang.getString(R.string.CommunityBannedBy, tdlib.cache().userName(member.bannedByUserId), Lang.getDate(member.banDate, java.util.concurrent.TimeUnit.SECONDS)));
          if (!rows.isEmpty()) {
            rows.add(new ListItem(ListItem.TYPE_SEPARATOR));
          }
          rows.add(new ListItem(ListItem.TYPE_CHAT_SMALL, R.id.btn_communityMember).setData(wrapper).setLongId(senderId).setBoolValue(member.memberId.getConstructor() == TdApi.MessageSenderUser.CONSTRUCTOR));
        }
      }
    } else if (administrators != null) {
      for (TdApi.CommunityAdministrator administrator : administrators) {
        DoubleTextWrapper wrapper = new DoubleTextWrapper(tdlib, administrator.userId, false);
        wrapper.setForcedSubtitle(describeAdministrator(administrator.status));
        if (!rows.isEmpty()) {
          rows.add(new ListItem(ListItem.TYPE_SEPARATOR));
        }
        rows.add(new ListItem(ListItem.TYPE_CHAT_SMALL, R.id.btn_communityMember).setData(wrapper).setLongId(administrator.userId));
      }
    }
    if (rows.isEmpty()) {
      items.add(new ListItem(ListItem.TYPE_DESCRIPTION, 0, 0, isBannedMode() ? R.string.CommunityBannedEmpty : R.string.CommunityAdministratorsEmpty));
    } else {
      items.add(new ListItem(ListItem.TYPE_SHADOW_TOP));
      items.addAll(rows);
      items.add(new ListItem(ListItem.TYPE_SHADOW_BOTTOM));
      items.add(new ListItem(ListItem.TYPE_DESCRIPTION, 0, 0, isBannedMode() ? R.string.CommunityBannedHint : R.string.CommunityAdministratorsHint));
    }
    adapter.setItems(items, false);
  }

  private static CharSequence describeAdministrator (TdApi.CommunityMemberStatus status) {
    if (status.getConstructor() == TdApi.CommunityMemberStatusCreator.CONSTRUCTOR) {
      return Lang.getString(R.string.CommunityAdminOwner);
    }
    if (status.getConstructor() != TdApi.CommunityMemberStatusAdministrator.CONSTRUCTOR) {
      return null;
    }
    TdApi.CommunityAdministratorRights rights = ((TdApi.CommunityMemberStatusAdministrator) status).rights;
    ArrayList<String> list = new ArrayList<>();
    if (rights.canChangeInfo) list.add(Lang.getString(R.string.CommunityRightChangeInfoShort));
    if (rights.canEditChatList) list.add(Lang.getString(R.string.CommunityRightEditChatsShort));
    if (rights.canBanMembers) list.add(Lang.getString(R.string.CommunityRightBanShort));
    if (rights.canPromoteMembers) list.add(Lang.getString(R.string.CommunityRightPromoteShort));
    if (list.isEmpty()) {
      return Lang.getString(R.string.CommunityAdminNoRights);
    }
    return android.text.TextUtils.join(", ", list);
  }

  @Override
  public void onClick (View v) {
    if (v.getId() != R.id.btn_communityMember) {
      return;
    }
    ListItem item = (ListItem) v.getTag();
    if (item == null) {
      return;
    }
    final long senderId = item.getLongId();
    TdApi.Community community = tdlib.cache().community(communityId());
    if (isBannedMode()) {
      final TdApi.MessageSender memberId = item.getBoolValue() ? new TdApi.MessageSenderUser(senderId) : new TdApi.MessageSenderChat(senderId);
      showOptions(tdlib.senderName(memberId),
        new int[] {R.id.btn_communityUnban, R.id.btn_cancel},
        new String[] {Lang.getString(R.string.CommunityUnban), Lang.getString(R.string.Cancel)},
        new int[] {OptionColor.NORMAL, OptionColor.NORMAL},
        new int[] {R.drawable.baseline_remove_circle_24, R.drawable.baseline_cancel_24},
        (itemView, id) -> {
          if (id == R.id.btn_communityUnban) {
            tdlib.send(new TdApi.ToggleCommunityMemberIsBanned(communityId(), memberId, false), (ok, error) -> {
              if (error != null) {
                UI.showError(error);
              } else {
                runOnUiThreadOptional(this::load);
              }
            });
          }
          return true;
        });
      return;
    }
    TdApi.CommunityAdministrator target = null;
    if (administrators != null) {
      for (TdApi.CommunityAdministrator administrator : administrators) {
        if (administrator.userId == senderId) {
          target = administrator;
          break;
        }
      }
    }
    if (target == null || target.status.getConstructor() != TdApi.CommunityMemberStatusAdministrator.CONSTRUCTOR) {
      // The owner: nothing to edit
      tdlib.ui().openPrivateProfile(this, senderId, null);
      return;
    }
    TdApi.CommunityMemberStatusAdministrator status = (TdApi.CommunityMemberStatusAdministrator) target.status;
    if (!status.canBeEdited || !CommunityController.canPromoteMembers(community)) {
      tdlib.ui().openPrivateProfile(this, senderId, null);
      return;
    }
    editAdministratorRights(this, tdlib, communityId(), senderId, status.rights, this::load);
  }

  /**
   * Shows the rights of a community administrator as checkboxes and saves the choice.
   * With no right checked the user stops being an administrator.
   *
   * @param currentRights Rights the user has now, or null when the user is being promoted
   */
  public static void editAdministratorRights (ViewController<?> context, Tdlib tdlib, long communityId, long userId, @Nullable TdApi.CommunityAdministratorRights currentRights, @Nullable Runnable after) {
    final boolean isPromotion = currentRights == null;
    ListItem[] items = new ListItem[] {
      new ListItem(ListItem.TYPE_CHECKBOX_OPTION, R.id.btn_communityRightChangeInfo, 0, R.string.CommunityRightChangeInfo, R.id.btn_communityRightChangeInfo, isPromotion || currentRights.canChangeInfo),
      new ListItem(ListItem.TYPE_CHECKBOX_OPTION, R.id.btn_communityRightEditChats, 0, R.string.CommunityRightEditChats, R.id.btn_communityRightEditChats, isPromotion || currentRights.canEditChatList),
      new ListItem(ListItem.TYPE_CHECKBOX_OPTION, R.id.btn_communityRightBan, 0, R.string.CommunityRightBan, R.id.btn_communityRightBan, isPromotion || currentRights.canBanMembers),
      new ListItem(ListItem.TYPE_CHECKBOX_OPTION, R.id.btn_communityRightPromote, 0, R.string.CommunityRightPromote, R.id.btn_communityRightPromote, !isPromotion && currentRights.canPromoteMembers)
    };
    SettingsWrapBuilder b = new SettingsWrapBuilder(R.id.btn_communityAdminRights)
      .setRawItems(items)
      .setSaveStr(R.string.Save)
      .addHeaderItem(Lang.getStringBold(isPromotion ? R.string.CommunityPromoteHeader : R.string.CommunityAdminRightsHeader, tdlib.cache().userName(userId)))
      .setIntDelegate((id, result) -> {
        boolean canChangeInfo = result.get(R.id.btn_communityRightChangeInfo) == R.id.btn_communityRightChangeInfo;
        boolean canEditChatList = result.get(R.id.btn_communityRightEditChats) == R.id.btn_communityRightEditChats;
        boolean canBanMembers = result.get(R.id.btn_communityRightBan) == R.id.btn_communityRightBan;
        boolean canPromoteMembers = result.get(R.id.btn_communityRightPromote) == R.id.btn_communityRightPromote;
        boolean any = canChangeInfo || canEditChatList || canBanMembers || canPromoteMembers;
        if (!any && isPromotion) {
          return;
        }
        // canManageCommunity means "is an administrator": all rights false demotes the user
        TdApi.CommunityAdministratorRights rights = new TdApi.CommunityAdministratorRights(any, canChangeInfo, canEditChatList, canPromoteMembers, canBanMembers);
        tdlib.send(new TdApi.SetCommunityMemberAdministratorRights(communityId, userId, rights), (ok, error) -> {
          if (error != null) {
            UI.showError(error);
          } else {
            UI.showToast(any ? R.string.CommunityAdminSaved : R.string.CommunityAdminDismissed, android.widget.Toast.LENGTH_SHORT);
            if (after != null) {
              tdlib.ui().post(after);
            }
          }
        });
      });
    if (!isPromotion) {
      b.addHeaderItem(Lang.getString(R.string.CommunityAdminRightsDismissHint));
    }
    context.showSettings(b);
  }
}
