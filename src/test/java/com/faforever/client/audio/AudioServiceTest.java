package com.faforever.client.audio;

import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.test.ServiceTest;
import com.faforever.client.theme.ThemeService;
import javafx.scene.media.AudioClip;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.core.io.ClassPathResource;
import org.testfx.util.WaitForAsyncUtils;

import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;


public class AudioServiceTest extends ServiceTest {

  public static final int SILENCE_BETWEEN_SOUNDS = 100;
  @InjectMocks
  private AudioService instance;

  @Mock
  private AudioClipPlayer audioClipPlayer;
  @Mock
  private ThemeService themeService;
  @Spy
  private NotificationPrefs notificationPrefs;

  @BeforeEach
  public void setUp() throws Exception {
    // Sounds are loaded lazily, so tests where no sound is played don't use this stub
    lenient().when(themeService.getThemeFileUrl(any())).thenReturn(
        new ClassPathResource(String.format("/%s", ThemeService.MENTION_SOUND)).getURL());

    notificationPrefs.setErrorSoundEnabled(true);
    notificationPrefs.setPrivateMessageSoundEnabled(true);
    notificationPrefs.setMentionSoundEnabled(true);
    notificationPrefs.setInfoSoundEnabled(true);
    notificationPrefs.setWarnSoundEnabled(true);
    notificationPrefs.setErrorSoundEnabled(true);
    notificationPrefs.setFriendJoinsGameSoundEnabled(true);
    notificationPrefs.setFriendOnlineSoundEnabled(true);
    notificationPrefs.setFriendPlaysGameSoundEnabled(true);
    notificationPrefs.setFriendOfflineSoundEnabled(true);
    notificationPrefs.setMatchFoundSoundEnabled(true);
    notificationPrefs.setSilenceBetweenSounds(SILENCE_BETWEEN_SOUNDS);

    instance.afterPropertiesSet();
  }

  @Test
  public void testNoSoundsWhenOff() throws Exception {
    notificationPrefs.setSoundsEnabled(false);
    instance.playChatMentionSound();
    instance.playPrivateMessageSound();
    instance.playInfoNotificationSound();
    instance.playAchievementUnlockedSound();
    instance.playErrorNotificationSound();
    instance.playWarnNotificationSound();
    instance.playFriendJoinsGameSound();
    instance.playFriendOnlineSound();
    instance.playFriendOfflineSound();
    instance.playFriendPlaysGameSound();
    instance.playMatchFoundSound();
    instance.playInfoNotificationSound();
    verify(audioClipPlayer, never()).playSound(any());
    verify(themeService, never()).getThemeFileUrl(any());
  }

  @Test
  public void testSoundIsLoadedOnlyOnce() throws Exception {
    instance.playChatMentionSound();
    WaitForAsyncUtils.sleep(SILENCE_BETWEEN_SOUNDS + 1, TimeUnit.MILLISECONDS);
    instance.playChatMentionSound();

    verify(themeService, times(1)).getThemeFileUrl(any());
    verify(audioClipPlayer, times(2)).playSound(any(AudioClip.class));
  }

  @Test
  public void testNoSoundsWhenIndividuallyOff() {
    notificationPrefs.setFriendJoinsGameSoundEnabled(false);
    notificationPrefs.setErrorSoundEnabled(false);
    notificationPrefs.setInfoSoundEnabled(false);
    notificationPrefs.setWarnSoundEnabled(false);
    notificationPrefs.setMentionSoundEnabled(false);
    notificationPrefs.setFriendOfflineSoundEnabled(false);
    notificationPrefs.setFriendOnlineSoundEnabled(false);
    notificationPrefs.setFriendPlaysGameSoundEnabled(false);
    notificationPrefs.setPrivateMessageSoundEnabled(false);
    notificationPrefs.setMatchFoundSoundEnabled(false);
    instance.playChatMentionSound();
    instance.playPrivateMessageSound();
    instance.playInfoNotificationSound();
    instance.playErrorNotificationSound();
    instance.playWarnNotificationSound();
    instance.playFriendJoinsGameSound();
    instance.playFriendOnlineSound();
    instance.playFriendOfflineSound();
    instance.playFriendPlaysGameSound();
    instance.playInfoNotificationSound();
    instance.playMatchFoundSound();
    verify(audioClipPlayer, never()).playSound(any());
  }

  @Test
  public void testNoDoubleSound() {
    instance.playChatMentionSound();
    instance.playChatMentionSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testSoundTurnedBackOn() {
    instance.playChatMentionSound();

    WaitForAsyncUtils.sleep(SILENCE_BETWEEN_SOUNDS + 1, TimeUnit.MILLISECONDS);

    instance.playChatMentionSound();

    verify(audioClipPlayer, times(2)).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayChatMentionSound() {
    instance.playChatMentionSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayPrivateMessageSound() {
    instance.playPrivateMessageSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayInfoNotificationSound() {
    instance.playInfoNotificationSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayWarnNotificationSound() {
    instance.playWarnNotificationSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayFriendOfflineSound() {
    instance.playFriendOfflineSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayFriendOnlineSound() {
    instance.playFriendOnlineSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayFriendPlaysGameSound() {
    instance.playFriendPlaysGameSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testPlayFriendJoinsGameSound() {
    instance.playFriendJoinsGameSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }

  @Test
  public void testMatchFoundSoundPlays() {
    instance.playMatchFoundSound();

    verify(audioClipPlayer).playSound(any(AudioClip.class));
  }
}
