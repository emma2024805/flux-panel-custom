package com.admin.service;

import com.admin.common.lang.R;

public interface DependencyCleanupService {

    R previewTunnel(Long id);

    R cleanupTunnel(Long id, String confirmName);

    R previewNode(Long id);

    R cleanupNode(Long id, String confirmName);
}
