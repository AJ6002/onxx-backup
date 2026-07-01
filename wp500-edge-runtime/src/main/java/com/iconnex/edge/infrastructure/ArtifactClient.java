package com.iconnex.edge.infrastructure;

import java.io.IOException;
import java.nio.file.Path;

public interface ArtifactClient {
    /**
     * Downloads an artifact from a presigned or public URL to the local target path.
     *
     * @param downloadUrl The source presigned URL.
     * @param targetPath  The local path to store the downloaded file.
     * @throws IOException If downloading fails.
     */
    void download(String downloadUrl, Path targetPath) throws IOException;
}
