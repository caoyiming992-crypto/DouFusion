package com.hhst.dydownloader.fusion;

import android.os.Bundle;

interface IDownloadBridge {
    Bundle enqueue(in Bundle request);
}
