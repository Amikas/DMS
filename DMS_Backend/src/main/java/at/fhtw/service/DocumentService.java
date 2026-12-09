package at.fhtw.service;

import at.fhtw.exception.DocumentServiceException;
import at.fhtw.dto.DocumentRequest;
import at.fhtw.dto.DocumentResponse;
import at.fhtw.dto.TagResponse;
import at.fhtw.entity.Document;
import at.fhtw.entity.DocumentStatus;
import at.fhtw.exception.ResourceNotFoundException;
import at.fhtw.mapper.DocumentMapper;
import at.fhtw.repository.CollectionDocumentRepository;
import at.fhtw.repository.DocumentRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Slf4j
@Transactional
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final CollectionDocumentRepository memberships;
    private final DocumentQueueSender queueSender;
    private final DocumentMapper mapper;
    private final ObjectStorageService objectStorage;
    private final SearchService searchService;

    public DocumentService(DocumentRepository documentRepository, CollectionDocumentRepository memberships,
                           DocumentMapper mapper, DocumentQueueSender queueSender,
                           ObjectStorageService objectStorage, SearchService searchService) {
        this.documentRepository = documentRepository;
        this.memberships = memberships;
        this.mapper = mapper;
        this.queueSender = queueSender;
        this.objectStorage = objectStorage;
        this.searchService = searchService;
    }

    public List<DocumentResponse> getAll() {
        return documentRepository.findAll().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    public DocumentResponse getById(Long id) {
        Document document = documentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + id));
        DocumentResponse response = toResponse(document);
        response.setTags(document.getTags().stream()
                .map(TagResponse::from)
                .sorted(Comparator.comparing(TagResponse::name))
                .toList());
        response.setOcrText(searchService.getOcrText(id));
        response.setStatus(DocumentMapper.statusWithSearch(document, response.getOcrText() != null).name());
        return response;
    }

    public DocumentResponse create(DocumentRequest request) {
        Document document = mapper.toEntity(request);
        document.setStatus(DocumentStatus.UPLOADED);
        Document saved = documentRepository.save(document);
        queueSender.sendDocumentUploaded(saved.getId(), saved.getFilePath());
        log.info("Enqueued OCR job for document id={}", saved.getId());
        return toResponse(saved);
    }

    public DocumentResponse upload(DocumentRequest request, MultipartFile file) {
        try {
            byte[] pdf = file.getBytes();
            if (pdf.length < 5 || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A PDF file is required");
            }
            if (file.getOriginalFilename() != null && file.getOriginalFilename().length() > 255) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "File name exceeds 255 characters");
            }
            String objectKey = UUID.randomUUID() + ".pdf";
            objectStorage.store(objectKey, pdf);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        try {
                            objectStorage.remove(objectKey);
                        } catch (RuntimeException ex) {
                            log.error("Failed to clean up rolled-back object {}", objectKey, ex);
                        }
                    }
                }
            });
            request.setFilePath(objectKey);
            request.setFileName(file.getOriginalFilename());
            request.setFileSize(file.getSize());
            request.setContentType("application/pdf");
            return create(request);
        } catch (IOException ex) {
            throw new DocumentServiceException("Failed to read PDF", ex);
        }
    }

    public DocumentResponse update(Long id, DocumentRequest request) {
        Document existing = documentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + id));
        existing.setTitle(request.getTitle());
        existing.setDescription(request.getDescription());
        existing.setFilePath(request.getFilePath());
        existing.setFileName(request.getFileName());
        existing.setFileSize(request.getFileSize());
        existing.setContentType(request.getContentType());
        Document updated = documentRepository.save(existing);
        return toResponse(updated);
    }

    public void delete(Long id) {
        Document document = documentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + id));
        // shortcut: DB, object storage and Elasticsearch are not atomic; cleanup runs first so a failure keeps the row for retry.
        searchService.delete(id);
        if (document.getFilePath() != null && !document.getFilePath().isBlank()) {
            objectStorage.remove(document.getFilePath());
        }
        memberships.deleteAll(memberships.findByDocument_Id(id));
        documentRepository.deleteById(id);
    }

    private DocumentResponse toResponse(Document document) {
        return mapper.toResponse(document);
    }
}
