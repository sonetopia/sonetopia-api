package com.sonetopia.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.sonetopia.model.ErrorCode;

/** Turns a stored audio into an MP3 with ffmpeg, for devices that play nothing else. */
@Service
public class Mp3ConversionService {

  private static final Logger logger = LoggerFactory.getLogger(Mp3ConversionService.class);
  // Enough for an audiobook of several hours, and below the proxy timeout of the server.
  private static final long TIMEOUT_SECONDS = 900;
  private static final long WAIT_FOR_SLOT_SECONDS = 60;

  private final String executable;
  // Each conversion keeps a CPU core busy, and the server also has to keep streaming.
  private final Semaphore slots = new Semaphore(2);

  public Mp3ConversionService(@Value("${spring.ffmpeg.path:ffmpeg}") String executable) {
    this.executable = executable;
  }

  /** Writes the MP3 to a new temporary file, which the caller has to delete. */
  public Path convert(Path source) throws IOException {
    boolean started = false;
    Path target = Files.createTempFile("sonetopia-", ".mp3");
    boolean converted = false;
    try {
      started = slots.tryAcquire(WAIT_FOR_SLOT_SECONDS, TimeUnit.SECONDS);
      if (!started) {
        throw new ApiException(ErrorCode.CONVERSION_BUSY, HttpStatus.SERVICE_UNAVAILABLE, "Too many conversions are running, try again in a minute");
      }
      run(source, target);
      converted = true;
      return target;
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new ApiException(ErrorCode.CONVERSION_FAILED, HttpStatus.INTERNAL_SERVER_ERROR, "Conversion interrupted", exception);
    } finally {
      if (started) {
        slots.release();
      }
      if (!converted) {
        Files.deleteIfExists(target);
      }
    }
  }

  private void run(Path source, Path target) throws InterruptedException {
    Process process;
    try {
      process = new ProcessBuilder(
        executable, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
        "-i", source.toString(),
        "-map", "0:a:0",
        "-c:a", "libmp3lame",
        "-b:a", "192k",
        // Older players cannot read the v2.4 tags ffmpeg writes by default.
        "-id3v2_version", "3",
        target.toString()
      ).redirectErrorStream(true).start();
    } catch (IOException exception) {
      throw new ApiException(
        ErrorCode.CONVERSION_FAILED,
        HttpStatus.INTERNAL_SERVER_ERROR,
        "ffmpeg is not installed or not configured",
        exception
      );
    }

    CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
      try {
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException exception) {
        throw new CompletionException(exception);
      }
    });

    try {
      if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        throw new ApiException(ErrorCode.CONVERSION_TIMED_OUT, HttpStatus.GATEWAY_TIMEOUT, "Conversion to MP3 timed out");
      }
    } finally {
      // Does nothing when ffmpeg has already finished.
      process.destroyForcibly();
    }

    if (process.exitValue() != 0) {
      logger.warn("ffmpeg could not convert {}: {}", source, output.join());
      throw new ApiException(ErrorCode.CONVERSION_FAILED, HttpStatus.UNPROCESSABLE_CONTENT, "This audio could not be converted to MP3");
    }
  }
}
