package com.faforever.client.audio;

import com.faforever.client.preferences.NotificationPrefs;
import com.faforever.client.theme.ThemeService;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.media.AudioClip;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Lazy
@Service
@Slf4j
@RequiredArgsConstructor
public class AudioService implements InitializingBean {

  private static final String ACHIEVEMENT_UNLOCKED_SOUND = "theme/sounds/achievementUnlockedSound.mp3";
  private static final String NOTIFICATION_INFO_SOUND = "theme/sounds/infoNotificationSound.mp3";
  private static final String NOTIFICATION_WARN_SOUND = "theme/sounds/warnNotificationSound.mp3";
  private static final String NOTIFICATION_ERROR_SOUND = "theme/sounds/errorNotificationSound.mp3";
  private static final String MENTION_SOUND = "theme/sounds/userMentionSound.mp3";
  private static final String PRIVATE_MESSAGE_SOUND = "theme/sounds/privateMessageSound.mp3";
  private static final String FRIEND_ONLINE_SOUND = "theme/sounds/friendOnlineSound.mp3";
  private static final String FRIEND_OFFLINE_SOUND = "theme/sounds/friendOfflineSound.mp3";
  private static final String FRIEND_JOINS_GAME_SOUND = "theme/sounds/friendJoinsGameSound.mp3";
  private static final String FRIEND_PLAYS_GAME_SOUND = "theme/sounds/friendPlaysGameSound.mp3";
  private static final String MATCH_FOUND_SOUND = "theme/sounds/matchFoundSound.mp3";

  private final AudioClipPlayer audioClipPlayer;
  private final ThemeService themeService;
  private final NotificationPrefs notificationPrefs;

  private final BooleanProperty playSounds = new SimpleBooleanProperty();

  /** Clips are loaded on first use rather than at startup, keyed by their theme-relative path. */
  private final Map<String, AudioClip> audioClips = new ConcurrentHashMap<>();

  private long lastPlayedSoundTime;

  @Override
  public void afterPropertiesSet() {
    playSounds.bind(notificationPrefs.soundsEnabledProperty());
  }

  private AudioClip loadSound(String sound) {
    try {
      return new AudioClip(themeService.getThemeFileUrl(sound).toString());
    } catch (IOException e) {
      throw new UncheckedIOException("Could not load sound " + sound, e);
    }
  }


  public void playChatMentionSound() {
    if (!notificationPrefs.isMentionSoundEnabled()) {
      return;
    }
    playSound(MENTION_SOUND);
  }


  public void playPrivateMessageSound() {
    if (!notificationPrefs.isPrivateMessageSoundEnabled()) {
      return;
    }
    playSound(PRIVATE_MESSAGE_SOUND);
  }


  public void playInfoNotificationSound() {
    if (!notificationPrefs.isInfoSoundEnabled()) {
      return;
    }
    playSound(NOTIFICATION_INFO_SOUND);
  }


  public void playWarnNotificationSound() {
    if (!notificationPrefs.isWarnSoundEnabled()) {
      return;
    }
    playSound(NOTIFICATION_WARN_SOUND);
  }


  public void playErrorNotificationSound() {
    if (!notificationPrefs.isErrorSoundEnabled()) {
      return;
    }
    playSound(NOTIFICATION_ERROR_SOUND);
  }


  public void playAchievementUnlockedSound() {
    playSound(ACHIEVEMENT_UNLOCKED_SOUND);
  }


  public void playFriendOnlineSound() {
    if (!notificationPrefs.isFriendOnlineSoundEnabled()) {
      return;
    }
    playSound(FRIEND_ONLINE_SOUND);
  }


  public void playFriendOfflineSound() {
    if (!notificationPrefs.isFriendOfflineSoundEnabled()) {
      return;
    }
    playSound(FRIEND_OFFLINE_SOUND);
  }


  public void playFriendJoinsGameSound() {
    if (!notificationPrefs.isFriendJoinsGameSoundEnabled()) {
      return;
    }
    playSound(FRIEND_JOINS_GAME_SOUND);
  }


  public void playFriendPlaysGameSound() {
    if (!notificationPrefs.isFriendPlaysGameSoundEnabled()) {
      return;
    }
    playSound(FRIEND_PLAYS_GAME_SOUND);
  }


  public void playMatchFoundSound() {
    if (!notificationPrefs.isMatchFoundSoundEnabled()) {
      return;
    }
    playSound(MATCH_FOUND_SOUND);
  }


  private void playSound(String sound) {
    if (!playSounds.get()) {
      return;
    }

    long currentTimeMillis = System.currentTimeMillis();
    if (currentTimeMillis - lastPlayedSoundTime < notificationPrefs.getSilenceBetweenSounds()) {
      return;
    }
    lastPlayedSoundTime = currentTimeMillis;

    AudioClip audioClip;
    try {
      audioClip = audioClips.computeIfAbsent(sound, this::loadSound);
    } catch (RuntimeException e) {
      log.warn("Could not load sound `{}`", sound, e);
      return;
    }
    audioClipPlayer.playSound(audioClip);
  }
}
