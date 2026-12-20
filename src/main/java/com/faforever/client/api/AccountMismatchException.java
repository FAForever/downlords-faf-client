package com.faforever.client.api;

/** A request meant for one user was not sent, because another account is signed in. */
public class AccountMismatchException extends RuntimeException {

  public AccountMismatchException(String message) {
    super(message);
  }
}
