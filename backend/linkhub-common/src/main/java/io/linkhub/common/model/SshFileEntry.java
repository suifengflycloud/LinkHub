package io.linkhub.common.model;

public record SshFileEntry(
        String name,
        String path,
        boolean directory,
        boolean symlink,
        long size,
        String permissions,
        String owner,
        String group,
        long modifiedAtEpochMs
) {}
