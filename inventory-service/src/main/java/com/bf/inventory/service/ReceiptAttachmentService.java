package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.nio.file.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
@Transactional
public class ReceiptAttachmentService {
    public record Attachment(UUID attachmentId,String invoiceImageUrl,String contentType,int byteLength){}
    public record Download(String contentType,byte[] content){}
    private final InventoryRepository repository;private final Path root;
    public ReceiptAttachmentService(InventoryRepository repository,@Value("${inventory.attachments.directory:}") String directory){this.repository=repository;this.root=directory.isBlank()?null:Path.of(directory).toAbsolutePath().normalize();}
    private void scope(InventoryIdentity who){if(who==null||who.branchId()==null||!java.util.Set.of("OWNER","MANAGER","STOREKEEPER").contains(who.role()))throw new InventoryException(403,"Receipt permission required");repository.scope(who);if(root==null)throw new InventoryException(503,"Attachment storage not configured");}
    private Path path(InventoryIdentity who,UUID id){Path file=root.resolve(who.tenantId().toString()).resolve(id+".bin").normalize();if(!file.startsWith(root))throw new InventoryException(400,"Invalid storage path");return file;}
    public Attachment upload(InventoryIdentity who,MultipartFile file){
        scope(who);if(file.isEmpty()||file.getSize()>5242880)throw new InventoryException(400,"Receipt image must be between 1 byte and 5 MiB");
        byte[] bytes;try{bytes=file.getBytes();}catch(IOException e){throw new InventoryException(503,"Cannot read uploaded image");}
        String type=contentType(bytes);UUID id=UUID.randomUUID();Path destination=path(who,id);
        try{Files.createDirectories(destination.getParent());Files.write(destination,bytes,StandardOpenOption.CREATE_NEW);
            String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            repository.jdbc().update("insert into receipt_attachments(attachment_id,tenant_id,branch_id,content_type,sha256,byte_length,created_by) values (?,?,?,?,?,?,?)",id,who.tenantId(),who.branchId(),type,sha,bytes.length,who.userId());
        }catch(IOException|java.security.NoSuchAlgorithmException|org.springframework.dao.DataAccessException e){try{Files.deleteIfExists(destination);}catch(IOException ignored){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Could not remove orphan receipt image {}",id);}throw new InventoryException(503,"Cannot persist receipt image");}
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCompletion(int status){if(status!=STATUS_COMMITTED)try{Files.deleteIfExists(destination);}catch(IOException e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Could not remove rolled-back image {}",id);}}});
        return new Attachment(id,"/api/v1/inventory/attachments/"+id,type,bytes.length);
    }
    public Download download(InventoryIdentity who,UUID id){
        scope(who);var rows=repository.jdbc().query("select content_type from receipt_attachments where tenant_id=? and branch_id=? and attachment_id=?",(r,n)->r.getString(1),who.tenantId(),who.branchId(),id);
        if(rows.isEmpty())throw new InventoryException(404,"Receipt image not found");try{return new Download(rows.getFirst(),Files.readAllBytes(path(who,id)));}catch(IOException e){throw new InventoryException(503,"Receipt image unavailable");}
    }
    public static String contentType(byte[] bytes){
        if(bytes.length>=8&&bytes[0]==(byte)137&&bytes[1]=='P'&&bytes[2]=='N'&&bytes[3]=='G'&&bytes[4]==13&&bytes[5]==10&&bytes[6]==26&&bytes[7]==10)return "image/png";
        if(bytes.length>=3&&bytes[0]==(byte)255&&bytes[1]==(byte)216&&bytes[2]==(byte)255)return "image/jpeg";
        throw new InventoryException(400,"Only PNG/JPEG receipt images are accepted");
    }
}
