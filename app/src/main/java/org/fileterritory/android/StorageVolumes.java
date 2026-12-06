package org.fileterritory.android;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class StorageVolumes {
    record Volume(String id, String uuid, String name, File directory, String state) {
        boolean mounted() {
            return isMounted(state);
        }
    }

    static boolean isMounted(String state) {
        return Environment.MEDIA_MOUNTED.equals(state) || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state);
    }

    static List<Volume> removable(Context context) {
        StorageManager manager = context.getSystemService(StorageManager.class);
        ArrayList<Volume> result = new ArrayList<>();
        for (StorageVolume storage : manager.getStorageVolumes()) {
            if (!storage.isRemovable() || storage.isPrimary()) continue;
            String uuid = storage.getUuid();
            String id = uuid != null && uuid.matches("[a-zA-Z0-9-]{1,64}") ? "removable-" + uuid : null;
            result.add(new Volume(id, id == null ? null : uuid, storage.getDescription(context), storage.getDirectory(), storage.getState()));
        }
        return result;
    }

    static File root(Context context, String id) {
        if (id.equals("primary")) return Environment.getExternalStorageDirectory();
        for (Volume volume : removable(context)) {
            if (id.equals(volume.id()) && volume.mounted()) return volume.directory();
        }
        return null;
    }

    private StorageVolumes() {}
}
