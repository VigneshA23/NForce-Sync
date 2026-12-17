package com.nforceone.sync.eod.dto;

import java.time.LocalDate;

/**
 * The date the caller is currently working, per their own shift — what Submit EOD should default to
 * and the latest date it should offer. Differs from the calendar date for a shift that crosses
 * midnight: on a 15:30-00:30 shift it is still the previous day from 00:00 until 15:30.
 *
 * @param workDate the current work date
 * @param zone     IANA id of the business zone the date was computed in, e.g. "Asia/Kolkata"
 */
public record EodWorkDateDto(LocalDate workDate, String zone) {
}
