package com.hhst.dydownloader.manager;

import java.io.IOException;
import java.util.List;

final class TransferFailure extends IOException {
  TransferFailure(String message, List<IOException> failures) {
    super(message, failures.stream().filter(TransferFailure::isNetworkError)
        .findFirst().orElse(failures.get(0)));
    for (var failure : failures) if (failure != getCause()) addSuppressed(failure);
  }

  // Network loss can affect a later mirror even if the first one returned a bad file.
  static IOException combine(IOException first, IOException next) {
    if (first == null || first == next) return next;
    if (!isNetworkError(first) && isNetworkError(next)) {
      next.addSuppressed(first);
      return next;
    }
    first.addSuppressed(next);
    return first;
  }

  static boolean isNetworkError(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof java.net.SocketException || cause instanceof java.net.UnknownHostException
          || cause instanceof java.net.ProtocolException
          || cause instanceof java.io.InterruptedIOException) return true;
    }
    return false;
  }
}
