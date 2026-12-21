package com.faforever.client.chat;

import com.faforever.client.chat.emoticons.Emoticon;
import com.faforever.client.chat.emoticons.EmoticonService;
import com.faforever.client.chat.emoticons.EmoticonsWindowController;
import com.faforever.client.chat.emoticons.Reaction;
import com.faforever.client.fx.WebViewConfigurer;
import com.faforever.client.i18n.I18n;
import com.faforever.client.notification.NotificationService;
import com.faforever.client.player.CountryFlagService;
import com.faforever.client.preferences.ChatPrefs;
import com.faforever.client.test.FakeTestException;
import com.faforever.client.test.PlatformTest;
import com.faforever.client.theme.ThemeService;
import com.faforever.client.ui.StageHolder;
import com.faforever.client.util.TimeService;
import javafx.beans.property.ReadOnlyIntegerWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.MapChangeListener;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.beans.factory.ObjectFactory;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static java.util.regex.Pattern.CASE_INSENSITIVE;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.core.Is.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentCaptor.captor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ChatMessagesViewControllerTest extends PlatformTest {

  @Mock
  private ChatService chatService;
  @Mock
  private TimeService timeService;
  @Mock
  private NotificationService notificationService;
  @Mock
  private ThemeService themeService;
  @Mock
  private WebViewConfigurer webViewConfigurer;
  @Mock
  private CountryFlagService countryFlagService;
  @Mock
  private EmoticonService emoticonService;
  @Mock
  private I18n i18n;
  @Spy
  private ChatPrefs chatPrefs;

  @Mock
  private EmoticonsWindowController emoticonsWindowController;

  @Mock
  private ObjectFactory<ChatMessageCell> chatMessageCellFactory;

  @InjectMocks
  private ChatMessageViewController instance;

  private final ChatChannel chatChannel = new ChatChannel("#testChannel");
  private final ChatChannelUser user = new ChatChannelUser("junit", chatChannel);


  @BeforeEach
  public void setup() throws Exception {
    lenient().when(chatService.getCurrentUsername()).thenReturn("junit");
    lenient().when(timeService.asShortTime(any())).thenReturn("now");
    lenient().when(emoticonsWindowController.getRoot()).thenReturn(new VBox());
    lenient().when(chatService.getMentionPattern())
             .thenReturn(Pattern.compile("(^|[^A-Za-z0-9-])" + Pattern.quote(user.getUsername()) + "([^A-Za-z0-9-]|$)",
                                         CASE_INSENSITIVE));

    Stage stage = mock(Stage.class);
    lenient().when(stage.focusedProperty()).thenReturn(new SimpleBooleanProperty());

    StageHolder.setStage(stage);


    loadFxml("theme/chat/chat_message_view.fxml", clazz -> {
      if (clazz == EmoticonsWindowController.class) {
        return emoticonsWindowController;
      }
      return instance;
    });

    instance.setChatChannel(chatChannel);
  }

  @Test
  public void testUpdateTypingState() {
    instance.messageTextField.appendText("a");
    verify(chatService).setActiveTypingState(any());

    instance.messageTextField.deleteText(0, 1);
    verify(chatService).setDoneTypingState(any());
  }

  @Test
  public void testUpdateTypingStateOnSend() {
    instance.messageTextField.appendText("a");
    verify(chatService).setActiveTypingState(any());

    when(chatService.sendMessageInBackground(any(), any())).thenReturn(completedFuture(null));

    fxApplicationThreadExecutor.executeAndWait(() -> instance.onSendMessage());
    verify(chatService, never()).setDoneTypingState(any());
  }

  @Test
  public void testTypingLabel() {
    assertFalse(instance.typingLabel.isVisible());

    runOnFxThreadAndWait(() -> chatChannel.createUserIfNecessary("test1", chatUser -> chatUser.setTyping(true)));

    verify(i18n).get("chat.typing.single", "test1");
    assertTrue(instance.typingLabel.isVisible());

    runOnFxThreadAndWait(() -> chatChannel.createUserIfNecessary("test2", chatUser -> chatUser.setTyping(true)));
    verify(i18n).get("chat.typing.double", "test1", "test2");
    assertTrue(instance.typingLabel.isVisible());

    runOnFxThreadAndWait(() -> chatChannel.createUserIfNecessary("test3", chatUser -> chatUser.setTyping(true)));
    verify(i18n).get("chat.typing.many");
    assertTrue(instance.typingLabel.isVisible());
  }

  @Test
  public void testOnSendMessageSuccessful() {
    String message = "Some message";
    instance.messageTextField.setText(message);
    when(chatService.sendMessageInBackground(any(), any())).thenReturn(completedFuture(null));

    runOnFxThreadAndWait(() -> instance.onSendMessage());

    verify(chatService).sendMessageInBackground(eq(chatChannel), eq(message));
    assertThat(instance.messageTextField.getText(), is(emptyString()));
    assertThat(instance.messageTextField.isDisable(), is(false));
  }

  @Test
  public void testOnSendMessageFailed() {
    String message = "Some message";
    instance.messageTextField.setText(message);

    CompletableFuture<Void> future = new CompletableFuture<>();
    future.completeExceptionally(new FakeTestException());
    when(chatService.sendMessageInBackground(any(), any())).thenReturn(future);

    runOnFxThreadAndWait(() -> instance.onSendMessage());

    verify(chatService).sendMessageInBackground(chatChannel, message);
    assertThat(instance.messageTextField.getText(), is(""));
    assertThat(instance.messageTextField.isDisable(), is(false));
  }

  @Test
  public void testOnEmoticonClicked() {
    ArgumentCaptor<Consumer<Emoticon>> captor = captor();

    verify(emoticonsWindowController).setOnEmoticonClicked(captor.capture());

    runOnFxThreadAndWait(() -> captor.getValue().accept(new Emoticon(List.of(":)"), "")));

    String expected = " " + ":)" + " ";
    assertEquals(" :) ", instance.messageTextField.getText());
    assertEquals(expected.length(), instance.messageTextField.getCaretPosition());
  }

  @Test
  public void testStaysAtEndWhenLastMessageGetsReaction() {
    Map<ChatMessage, VBox> nodes = new HashMap<>();
    ChatMessage lastMessage = showMessages(nodes);
    assertEquals(0, hiddenHeight(nodes.get(lastMessage)), 1);

    addReaction(lastMessage);

    assertEquals(45, nodes.get(lastMessage).getHeight(), 1);
    assertEquals(0, hiddenHeight(nodes.get(lastMessage)), 1);
  }

  @Test
  public void testDoesNotScrollOnReactionWhenLastMessageIsPartiallyVisible() {
    Map<ChatMessage, VBox> nodes = new HashMap<>();
    ChatMessage lastMessage = showMessages(nodes);
    VirtualizedScrollPane<?> scrollPane = (VirtualizedScrollPane<?>) instance.messagesContainer.getChildren().getFirst();
    runOnFxThreadAndWait(() -> scrollPane.scrollYBy(-10));
    layout();
    assertEquals(10, hiddenHeight(nodes.get(lastMessage)), 1);

    addReaction(lastMessage);

    assertEquals(45, nodes.get(lastMessage).getHeight(), 1);
    assertEquals(35, hiddenHeight(nodes.get(lastMessage)), 1);
  }

  private ChatMessage showMessages(Map<ChatMessage, VBox> nodes) {
    when(chatMessageCellFactory.getObject()).thenAnswer(_ -> createCell(nodes));
    Instant now = Instant.now();
    List<ChatMessage> messages = IntStream.range(0, 50)
                                          .mapToObj(i -> new ChatMessage(String.valueOf(i), now.plusSeconds(i), user,
                                                                         "hello", ChatMessage.Type.MESSAGE, null))
                                          .toList();

    // Registered first so that the message has already grown when the controller is notified
    ChatMessage lastMessage = messages.getLast();
    lastMessage.getReactions()
               .addListener((MapChangeListener<Emoticon, Map<String, String>>) _ -> nodes.get(lastMessage)
                                                                                        .getChildren()
                                                                                        .add(new Rectangle(10, 25)));

    runOnFxThreadAndWait(() -> {
      new Scene(instance.getRoot(), 400, 300);
      messages.forEach(chatChannel::addMessage);
    });
    layout();
    return lastMessage;
  }

  private void addReaction(ChatMessage message) {
    runOnFxThreadAndWait(() -> chatChannel.addReaction(
        new Reaction("reaction", message.getId(), new Emoticon(List.of(":)"), ""), "junit")));
    layout();
  }

  private ChatMessageCell createCell(Map<ChatMessage, VBox> nodes) {
    VBox node = new VBox(new Rectangle(10, 20));
    ChatMessageCell cell = mock(ChatMessageCell.class);
    lenient().when(cell.getNode()).thenReturn(node);
    lenient().when(cell.showDetailsProperty()).thenReturn(new SimpleBooleanProperty());
    lenient().when(cell.indexProperty()).thenReturn(new ReadOnlyIntegerWrapper().getReadOnlyProperty());
    lenient().when(cell.itemProperty()).thenReturn(new ReadOnlyObjectWrapper<ChatMessage>().getReadOnlyProperty());
    lenient().doAnswer(invocation -> {
      ChatMessage message = invocation.getArgument(0);
      nodes.put(message, node);
      lenient().when(cell.getItem()).thenReturn(message);
      return null;
    }).when(cell).updateItem(any());
    return cell;
  }

  private void layout() {
    for (int i = 0; i < 5; i++) {
      runOnFxThreadAndWait(() -> {
        instance.getRoot().resize(400, 300);
        instance.getRoot().applyCss();
        instance.getRoot().layout();
      });
    }
  }

  private double hiddenHeight(VBox node) {
    double end = instance.messagesContainer.localToScene(instance.messagesContainer.getLayoutBounds()).getMaxY();
    return Math.max(0, node.localToScene(node.getLayoutBounds()).getMaxY() - end);
  }
}
