package com.faforever.client.fx.contextmenu;

import com.faforever.client.avatar.Avatar;
import com.faforever.client.avatar.AvatarService;
import com.faforever.client.builders.PlayerInfoBuilder;
import com.faforever.client.config.ClientProperties;
import com.faforever.client.config.ServerRegion;
import com.faforever.client.i18n.I18n;
import com.faforever.client.player.SocialStatus;
import com.faforever.client.test.PlatformTest;
import org.instancio.Instancio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class AvatarPickerCustomMenuItemControllerTest extends PlatformTest {

  @Mock
  private AvatarService avatarService;
  @Mock
  private I18n i18n;
  @Spy
  private ClientProperties clientProperties;
  @InjectMocks
  private AvatarPickerCustomMenuItemController instance;

  @BeforeEach
  public void setUp() throws Exception {
    loadFxml("theme/chat/avatar_picker_menu_item.fxml", clazz -> instance);
  }

  @Test
  public void testVisibleItemIfThereAvailableAvatars() throws Exception {
    List<Avatar> avatars = Instancio.createList(Avatar.class);
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(avatars));

    runOnFxThreadAndWait(
        () -> instance.setObject(PlayerInfoBuilder.create().defaultValues().socialStatus(SocialStatus.SELF).get()));

    assertTrue(instance.getRoot().isVisible());
    assertTrue(instance.avatarComboBox.isVisible());
    assertEquals(avatars.size() + 1, instance.avatarComboBox.getItems().size()); // 3 avatars and 1 no avatar
  }

  @Test
  public void testInvisibleItemIfPlayerIsNotSelf() {
    runOnFxThreadAndWait(
        () -> instance.setObject(PlayerInfoBuilder.create().defaultValues().socialStatus(SocialStatus.OTHER).get()));

    assertFalse(instance.getRoot().isVisible());
  }

  @Test
  public void testInvisibleItemIfNoAvailableAvatars() {
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(Collections.emptyList()));

    runOnFxThreadAndWait(
        () -> instance.setObject(PlayerInfoBuilder.create().defaultValues().socialStatus(SocialStatus.SELF).get()));

    assertFalse(instance.getRoot().isVisible());
  }

  @Test
  public void testSelectAvatar() throws Exception {
    Avatar avatar = Instancio.create(Avatar.class);
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(Collections.singletonList(avatar)));

    runOnFxThreadAndWait(
        () -> instance.setObject(PlayerInfoBuilder.create().defaultValues().socialStatus(SocialStatus.SELF).get()));
    runOnFxThreadAndWait(() -> instance.avatarComboBox.getSelectionModel().select(1)); // 0 index - no avatar

    verify(avatarService).changeAvatar(avatar);
  }

  @Test
  public void testCurrentAvatarIsFoundInAnotherRegion() throws Exception {
    clientProperties.setRegion(ServerRegion.RUSSIA);
    Avatar fromLobby = new Avatar(null, URI.create("https://content.faforever.com/faf/avatars/a.png").toURL(), "a");
    Avatar fromApi = new Avatar(1, URI.create("https://content.ru.faforever.com/faf/avatars/a.png").toURL(), "a");
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(List.of(fromApi)));

    runOnFxThreadAndWait(() -> instance.setObject(
        PlayerInfoBuilder.create().defaultValues().avatar(fromLobby).socialStatus(SocialStatus.SELF).get()));

    assertEquals(fromApi, instance.avatarComboBox.getSelectionModel().getSelectedItem());
  }

  @Test
  public void testCurrentAvatarIsFoundWhenBothNameTheUsualAddress() throws Exception {
    clientProperties.setRegion(ServerRegion.RUSSIA);
    Avatar fromLobby = new Avatar(null, URI.create("https://content.faforever.com/faf/avatars/a.png").toURL(), "a");
    Avatar fromApi = new Avatar(1, URI.create("https://content.faforever.com/faf/avatars/a.png").toURL(), "a");
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(List.of(fromApi)));

    runOnFxThreadAndWait(() -> instance.setObject(
        PlayerInfoBuilder.create().defaultValues().avatar(fromLobby).socialStatus(SocialStatus.SELF).get()));

    assertEquals(fromApi, instance.avatarComboBox.getSelectionModel().getSelectedItem());
  }

  @Test
  public void testNoAvatarIsSelectedForAPlayerWithoutOne() throws Exception {
    Avatar avatar = Instancio.create(Avatar.class);
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(Collections.singletonList(avatar)));
    when(i18n.get("chat.userContext.noAvatar")).thenReturn("no avatar");

    runOnFxThreadAndWait(() -> instance.setObject(
        PlayerInfoBuilder.create().defaultValues().avatar(null).socialStatus(SocialStatus.SELF).get()));

    assertTrue(instance.getRoot().isVisible());
    assertEquals("no avatar", instance.avatarComboBox.getSelectionModel().getSelectedItem().description());
    verify(avatarService, never()).changeAvatar(any());
  }

  @Test
  public void testSelectNoAvatar() throws Exception {
    Avatar avatar = Instancio.create(Avatar.class);
    when(avatarService.getAvailableAvatars()).thenReturn(CompletableFuture.completedFuture(Collections.singletonList(avatar)));
    when(i18n.get("chat.userContext.noAvatar")).thenReturn("no avatar");

    runOnFxThreadAndWait(() -> instance.setObject(
        PlayerInfoBuilder.create().defaultValues().avatar(avatar).socialStatus(SocialStatus.SELF).get()));
    assertEquals(avatar, instance.avatarComboBox.getSelectionModel().getSelectedItem());

    runOnFxThreadAndWait(() -> instance.avatarComboBox.getSelectionModel().select(0)); // 0 index - no avatar
    assertEquals("no avatar", instance.avatarComboBox.getSelectionModel().getSelectedItem().description());
  }
}