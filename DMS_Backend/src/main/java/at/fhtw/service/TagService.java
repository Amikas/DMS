package at.fhtw.service;

import at.fhtw.dto.TagRequest;
import at.fhtw.dto.TagResponse;
import at.fhtw.entity.Document;
import at.fhtw.entity.Tag;
import at.fhtw.exception.DuplicateTagException;
import at.fhtw.exception.ResourceNotFoundException;
import at.fhtw.repository.DocumentRepository;
import at.fhtw.repository.TagRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;

@Service
@Transactional
public class TagService {
    private final TagRepository tags;
    private final DocumentRepository documents;

    public TagService(TagRepository tags, DocumentRepository documents) {
        this.tags = tags;
        this.documents = documents;
    }

    @Transactional(readOnly = true)
    public List<TagResponse> getAll() {
        return tags.findAllByOrderByNameAsc().stream().map(TagResponse::from).toList();
    }

    public TagResponse create(TagRequest request) {
        String name = request.name().strip().toLowerCase(Locale.ROOT);
        if (name.length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tag name exceeds 255 characters");
        }
        try {
            // The unique name constraint also handles concurrent requests for the same tag.
            return TagResponse.from(tags.saveAndFlush(new Tag(name)));
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicateTagException(ex);
        }
    }

    public void assign(Long documentId, Long tagId) {
        Document document = findDocument(documentId);
        Tag tag = tags.findById(tagId)
                .orElseThrow(() -> new ResourceNotFoundException("Tag not found with id: " + tagId));
        document.getTags().add(tag);
    }

    public void remove(Long documentId, Long tagId) {
        Document document = findDocument(documentId);
        document.getTags().removeIf(tag -> tag.getId().equals(tagId));
    }

    private Document findDocument(Long id) {
        return documents.findForTagUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + id));
    }
}
