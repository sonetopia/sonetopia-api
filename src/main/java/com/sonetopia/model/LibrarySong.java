package com.sonetopia.model;

import java.util.UUID;

/** What tells whether an audio of the library is a certain song. */
public record LibrarySong(UUID id, String title, String author, Integer duration, String sourceUrl) {}
