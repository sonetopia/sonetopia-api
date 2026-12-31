package com.sonetopia.model;

/**
 * How full Sonetopia is, for anyone to see.
 *
 * @param users verified users
 * @param free seats nobody has or has been offered, null without a limit
 * @param waiting people on the waiting list
 */
public record SeatsResponse(long users, Long free, long waiting) {}
