package com.admin.service;

import com.admin.common.dto.MultiTunnelGroupDto;
import com.admin.common.lang.R;

public interface MultiTunnelService {

    R listDrafts();

    R createDraft(MultiTunnelGroupDto dto);

    R updateDraft(MultiTunnelGroupDto dto);

    R deleteDraft(Long id);

    R validateDraft(MultiTunnelGroupDto dto);

    R publish(Long id);

    R stopPublication(Long id);

    R resumePublication(Long id);
}
