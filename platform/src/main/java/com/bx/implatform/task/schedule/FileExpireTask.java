package com.bx.implatform.task.schedule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.bx.implatform.annotation.RedisLock;
import com.bx.implatform.config.props.WarehouseProperties;
import com.bx.implatform.contant.RedisKey;
import com.bx.implatform.entity.FileInfo;
import com.bx.implatform.service.FileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.time.DateUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Date;
import java.util.List;

/**
 * 过期文件清理任务
 *
 * @author Blue
 * @version 1.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FileExpireTask {

    private final FileService fileService;
    private final WarehouseProperties properties;

    @RedisLock(prefixKey = RedisKey.IM_LOCK_FILE_TASK)
    @Scheduled(cron = "0 0 3 * * ?")
    public void run() {
        log.info("【定时任务】过期文件处理...");
        int batchSize = 100;
        long lastId = 0;
        Date cutoff = DateUtils.addDays(new Date(), -properties.getExpireIn());
        while (true) {
            List<FileInfo> files = loadBatch(lastId, batchSize, cutoff);
            for (FileInfo file : files) {
                lastId = file.getId();
                try {
                    fileService.expireAttachment(lastId, cutoff);
                } catch (IOException e) {
                    log.warn("Warehouse attachment expiry failed for file {}", lastId, e);
                }
            }
            if (files.size() < batchSize) {
                return;
            }
        }
    }

    List<FileInfo> loadBatch(long lastId, int size, Date cutoff) {
        LambdaQueryWrapper<FileInfo> wrapper = Wrappers.lambdaQuery();
        wrapper.gt(FileInfo::getId, lastId);
        wrapper.isNotNull(FileInfo::getWarehouseKey);
        wrapper.eq(FileInfo::getIsPermanent, false);
        wrapper.le(FileInfo::getUploadTime, cutoff);
        wrapper.orderByAsc(FileInfo::getId);
        wrapper.last("limit " + size);
        return fileService.list(wrapper);
    }

}
