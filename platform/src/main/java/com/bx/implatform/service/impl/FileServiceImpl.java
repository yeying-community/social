package com.bx.implatform.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.bx.implatform.contant.Constant;
import com.bx.implatform.entity.FileInfo;
import com.bx.implatform.enums.FileType;
import com.bx.implatform.enums.ResultCode;
import com.bx.implatform.exception.GlobalException;
import com.bx.implatform.mapper.FileInfoMapper;
import com.bx.implatform.service.FileService;
import com.bx.implatform.thirdparty.WarehouseStorage;
import com.bx.implatform.util.FileUtil;
import com.bx.implatform.util.ImageUtil;
import com.bx.implatform.vo.UploadImageVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.DigestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.Objects;
import javax.imageio.ImageIO;

/**
 * 文件上传服务
 *
 * author: Blue date: 2024-09-28 version: 1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileServiceImpl extends ServiceImpl<FileInfoMapper, FileInfo> implements FileService {

    private final WarehouseStorage warehouse;

    private String upload(String filename, InputStreamSource source, long size) throws IOException {
        String key = warehouse.upload(filename, source, size);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        warehouse.delete(key);
                    } catch (IOException e) {
                        log.error("Failed to remove rolled-back Warehouse attachment {}", key, e);
                    }
                }
            }
        });
        return key;
    }

    private String digest(MultipartFile file) throws IOException {
        try (InputStream input = file.getInputStream()) {
            return DigestUtils.md5DigestAsHex(input);
        }
    }

    @Transactional
    @Override
    public String uploadFile(MultipartFile file) {
        try {
            // 文件名长度校验
            checkFileNameLength(file);
            // 大小校验
            if (file.getSize() > Constant.MAX_FILE_SIZE) {
                throw new GlobalException(ResultCode.PROGRAM_ERROR, "文件大小不能超过20M");
            }
            // 如果文件已存在，直接复用
            String md5 = digest(file);
            FileInfo fileInfo = reuseFile(md5, FileType.FILE.code(), false);
            if (!Objects.isNull(fileInfo)) {
                return fileInfo.getFilePath();
            }
            // 上传
            String key = upload(file.getOriginalFilename(), file, file.getSize());
            String url = warehouse.publicUrl(key);
            saveFileInfo(file, md5, key, url);
            return url;
        } catch (IOException e) {
            log.error("Warehouse 上传失败，{}", e.getMessage(), e);
            throw new GlobalException(ResultCode.PROGRAM_ERROR, "上传文件失败");
        }
    }

    @Transactional
    @Override
    public UploadImageVO uploadImage(MultipartFile file, Boolean isPermanent,Long thumbSize) {
        try {
            // 文件名长度校验
            checkFileNameLength(file);
            // 大小校验
            if (file.getSize() > Constant.MAX_IMAGE_SIZE) {
                throw new GlobalException(ResultCode.PROGRAM_ERROR, "图片大小不能超过20M");
            }
            // 图片格式校验
            if (!FileUtil.isImage(file.getOriginalFilename())) {
                throw new GlobalException(ResultCode.PROGRAM_ERROR, "图片格式不合法");
            }
            UploadImageVO vo = new UploadImageVO();
            // 获取图片长度和宽度
            BufferedImage bufferedImage;
            try (InputStream input = file.getInputStream()) {
                bufferedImage = ImageIO.read(input);
            }
            if(!Objects.isNull(bufferedImage)){
                vo.setWidth(bufferedImage.getWidth());
                vo.setHeight(bufferedImage.getHeight());
            }
            // 如果文件已存在，直接复用
            String md5 = digest(file);
            FileInfo fileInfo = reuseFile(md5, FileType.IMAGE.code(), isPermanent);
            if (!Objects.isNull(fileInfo)) {
                vo.setOriginUrl(fileInfo.getFilePath());
                vo.setThumbUrl(fileInfo.getCompressedPath());
                return vo;
            }
            // 上传原图
            String key = upload(file.getOriginalFilename(), file, file.getSize());
            vo.setOriginUrl(warehouse.publicUrl(key));
            if (file.getSize() > thumbSize * 1024) {
                byte[] imageByte = ImageUtil.compressForScale(file.getBytes(), thumbSize);
                String thumbKey = upload(file.getOriginalFilename(), new ByteArrayResource(imageByte), imageByte.length);
                vo.setThumbUrl(warehouse.publicUrl(thumbKey));
                // 保存文件信息
                saveImageFileInfo(file, md5, key, vo.getOriginUrl(), vo.getThumbUrl(), isPermanent);
            } else {
                // 小于50k，用原图充当缩略图
                vo.setThumbUrl(vo.getOriginUrl());
                // 保存文件信息,由于缩略图不允许删除，此时原图也不允许删除
                saveImageFileInfo(file, md5, key, vo.getOriginUrl(), vo.getThumbUrl(), true);
            }
            return vo;
        } catch (IOException e) {
            log.error("Warehouse 上传失败，{}", e.getMessage(), e);
            throw new GlobalException(ResultCode.PROGRAM_ERROR, "图片上传失败");
        }
    }

    private FileInfo reuseFile(String md5, Integer fileType, boolean permanent) throws IOException {
        LambdaQueryWrapper<FileInfo> wrapper = Wrappers.lambdaQuery();
        wrapper.isNotNull(FileInfo::getWarehouseKey);
        wrapper.eq(FileInfo::getMd5, md5);
        wrapper.eq(FileInfo::getFileType, fileType);
        // Prefer the replacement upload after a missing object forced a cache miss.
        wrapper.orderByDesc(FileInfo::getId).last("limit 1");
        FileInfo existing = getOne(wrapper);
        if (existing == null || !warehouse.canReuse(existing.getWarehouseKey(), existing.getFilePath(),
                existing.getCompressedPath())) return null;
        boolean retained = lambdaUpdate().eq(FileInfo::getId, existing.getId())
            .set(FileInfo::getUploadTime, new Date())
            .set(permanent, FileInfo::getIsPermanent, true).update();
        return retained ? existing : null;
    }

    @Transactional(rollbackFor = IOException.class)
    @Override
    public void expireAttachment(long id, Date cutoff) throws IOException {
        FileInfo expired = lambdaQuery().eq(FileInfo::getId, id)
            .isNotNull(FileInfo::getWarehouseKey).eq(FileInfo::getIsPermanent, false)
            .le(FileInfo::getUploadTime, cutoff).last("FOR UPDATE").one();
        if (expired != null) {
            warehouse.delete(expired.getWarehouseKey());
            removeById(id);
        }
    }

    private void saveImageFileInfo(MultipartFile file, String md5, String key, String filePath, String compressedPath,
        Boolean isPermanent) throws IOException {
        FileInfo fileInfo = new FileInfo();
        fileInfo.setFileName(file.getOriginalFilename());
        fileInfo.setFileSize(file.getSize());
        fileInfo.setFileType(FileType.IMAGE.code());
        fileInfo.setWarehouseKey(key);
        fileInfo.setFilePath(filePath);
        fileInfo.setCompressedPath(compressedPath);
        fileInfo.setMd5(md5);
        fileInfo.setIsPermanent(isPermanent);
        fileInfo.setUploadTime(new Date());
        this.save(fileInfo);
    }

    private void saveFileInfo(MultipartFile file, String md5, String key, String filePath) throws IOException {
        FileInfo fileInfo = new FileInfo();
        fileInfo.setFileName(file.getOriginalFilename());
        fileInfo.setFileSize(file.getSize());
        fileInfo.setFileType(FileType.FILE.code());
        fileInfo.setWarehouseKey(key);
        fileInfo.setFilePath(filePath);
        fileInfo.setMd5(md5);
        fileInfo.setIsPermanent(false);
        fileInfo.setUploadTime(new Date());
        this.save(fileInfo);
    }

    private void checkFileNameLength(MultipartFile file){
        if (file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()) {
            throw new GlobalException("缺少文件名");
        }
        if (file.getOriginalFilename().length() > Constant.MAX_FILE_NAME_LENGTH) {
            throw new GlobalException("文件名长度不能超过" + Constant.MAX_FILE_NAME_LENGTH);
        }
    }
}
