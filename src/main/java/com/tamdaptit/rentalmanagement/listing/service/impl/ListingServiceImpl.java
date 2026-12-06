package com.tamdaptit.rentalmanagement.listing.service.impl;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import com.tamdaptit.rentalmanagement.common.dto.PageResponse;
import com.tamdaptit.rentalmanagement.common.exception.AppException;
import com.tamdaptit.rentalmanagement.common.exception.ErrorCode;
import com.tamdaptit.rentalmanagement.identity.entity.User;
import com.tamdaptit.rentalmanagement.identity.entity.enums.UserStatus;
import com.tamdaptit.rentalmanagement.identity.repository.UserRepository;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingContentRequest;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingRequest;
import com.tamdaptit.rentalmanagement.listing.dto.request.ListingSearchRequest;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingPriceStatisticsResponse;
import com.tamdaptit.rentalmanagement.listing.dto.response.ListingResponse;
import com.tamdaptit.rentalmanagement.listing.entity.Listing;
import com.tamdaptit.rentalmanagement.listing.entity.enums.ListingStatus;
import com.tamdaptit.rentalmanagement.listing.mapper.ListingMapper;
import com.tamdaptit.rentalmanagement.listing.repository.ListingRepository;
import com.tamdaptit.rentalmanagement.listing.service.ListingService;
import com.tamdaptit.rentalmanagement.notification.entity.enums.NotificationType;
import com.tamdaptit.rentalmanagement.notification.service.NotificationPublisher;
import com.tamdaptit.rentalmanagement.property.mapper.PropertyMapper;
import com.tamdaptit.rentalmanagement.property.repository.PropertyAmenityRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyImageRepository;
import com.tamdaptit.rentalmanagement.property.repository.PropertyRepository;
import com.tamdaptit.rentalmanagement.rental.service.impl.RentalAvailabilityService;
import com.tamdaptit.rentalmanagement.room.entity.Room;
import com.tamdaptit.rentalmanagement.room.entity.RoomAmenity;
import com.tamdaptit.rentalmanagement.room.entity.RoomImage;
import com.tamdaptit.rentalmanagement.room.entity.enums.RoomRentalStatus;
import com.tamdaptit.rentalmanagement.room.mapper.RoomMapper;
import com.tamdaptit.rentalmanagement.room.repository.RoomAmenityRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomImageRepository;
import com.tamdaptit.rentalmanagement.room.repository.RoomRepository;
import com.tamdaptit.rentalmanagement.subscription.dto.request.BoostAllocationRequest;
import com.tamdaptit.rentalmanagement.subscription.dto.response.BoostAllocationResponse;
import com.tamdaptit.rentalmanagement.subscription.dto.response.CurrentSubscriptionResponse;
import com.tamdaptit.rentalmanagement.subscription.entity.ServiceSubscriptionPeriod;
import com.tamdaptit.rentalmanagement.subscription.repository.BoostAllocationRepository;
import com.tamdaptit.rentalmanagement.subscription.repository.ServiceSubscriptionPeriodRepository;
import com.tamdaptit.rentalmanagement.subscription.service.BoostAllocationService;
import com.tamdaptit.rentalmanagement.subscription.service.ServiceSubscriptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ListingServiceImpl implements ListingService {
    private final ListingRepository repository;
    private final RoomRepository roomRepository;
    private final UserRepository userRepository;
    private final ServiceSubscriptionService subscriptions;
    private final ServiceSubscriptionPeriodRepository periods;
    private final BoostAllocationRepository boosts;
    // Boost allocation also refreshes listings; resolve it only after the listing service is initialized.
    private final ObjectProvider<BoostAllocationService> boostAllocationService;
    private final ListingMapper mapper;
    private final Clock subscriptionClock;
    private final RoomMapper roomMapper;
    private final RentalAvailabilityService booking;
    private final RoomAmenityRepository roomAmenities;
    private final RoomImageRepository roomImages;
    private final NotificationPublisher notifications;
    private final PropertyRepository properties;
    private final PropertyAmenityRepository propertyAmenities;
    private final PropertyImageRepository propertyImages;
    private final PropertyMapper propertyMapper;

    private LocalDateTime now() {
        return LocalDateTime.now(subscriptionClock).truncatedTo(ChronoUnit.SECONDS);
    }

    private User lockOwner(String id) {
        User user = userRepository.findByIdForUpdate(id)
            .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.USER_INACTIVE);
        }

        return user;
    }

    private Listing findOwned(String ownerId, String id) {
        return repository.findByIdAndProperty_Landlord_Id(id, ownerId)
            .orElseThrow(() -> new AppException(ErrorCode.LISTING_NOT_FOUND));
    }

    @Override
    @Transactional
    public ListingResponse create(String landlordId, ListingRequest request) {
        if (
            (request.boostSubscriptionId() == null) != (request.boostPriorityLevel() == null) ||
            (request.boostSubscriptionId() != null &&
                    (request.boostSubscriptionId().isBlank() ||
                        (request.priorityLevel() != null && request.priorityLevel() != 0)))
        ) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        lockOwner(landlordId);
        var property = properties.findLockedById(request.propertyId())
            .orElseThrow(() -> new AppException(ErrorCode.PROPERTY_NOT_FOUND));
        if (!property.getLandlord().getId().equals(landlordId)) {
            throw new AppException(ErrorCode.NOT_PROPERTY_OWNER);
        }

        var listing = Listing.builder()
            .property(property)
            .title(request.title().trim())
            .description(request.description())
            .slug(UUID.randomUUID().toString())
            .build();
        submit(listing, landlordId, now());
        selectPackagePriority(
            listing,
            subscriptions.getCurrent(landlordId),
            request.priorityLevel() == null ? 0 : request.priorityLevel()
        );
        repository.saveAndFlush(listing);
        if (request.boostSubscriptionId() != null) {
            boostAllocationService.getObject()
                .assign(
                    landlordId,
                    listing.getId(),
                    new BoostAllocationRequest(
                        request.boostSubscriptionId(),
                        request.boostPriorityLevel()
                    )
                );
        }

        return response(repository.saveAndFlush(listing));
    }

    private void checkQuota(
        Listing listing,
        String landlordId,
        LocalDateTime time
    ) {
        var current = subscriptions.getCurrent(landlordId);
        if (!current.canSubmitListings()) {
            throw new AppException(ErrorCode.NO_ACTIVE_SUBSCRIPTION);
        }

        String excludeId = listing.getId() == null ? "" : listing.getId();
        // Locking reads see the latest committed rows even when an admin transaction read before waiting for the owner lock.
        var live = repository.findByProperty_Landlord_Id(landlordId)
            .stream()
            .filter(l -> !l.getId().equals(excludeId) && holdsQuota(l, time))
            .toList();
        if (live.stream().anyMatch(l -> l.getProperty().getId().equals(listing.getProperty().getId()))) {
            throw new AppException(ErrorCode.ACTIVE_LISTING_EXISTED);
        }

        if (
            !roomRepository
                .existsByProperty_IdAndRentalStatus(listing.getProperty().getId(), RoomRentalStatus.AVAILABLE)
        ) {
            throw new AppException(ErrorCode.ROOM_NOT_AVAILABLE);
        }
    }

    private void submit(
        Listing listing,
        String landlordId,
        LocalDateTime time
    ) {
        checkQuota(listing, landlordId, time);
        var current = subscriptions.getCurrent(landlordId);
        consumePosting(listing, landlordId, current);
        listing.setStatus(ListingStatus.PENDING);
        listing.setSubmittedAt(time);
        listing.setPendingExpiresAt(time.plusDays(7));
        listing.setRejectionReason(null);
        listing.setApprovedBy(null);
        listing.setApprovedAt(null);
        clearSelection(listing);
        listing.setPriorityLevel(0);
    }

    private boolean samePeriod(ServiceSubscriptionPeriod period, String id) {
        return Objects.equals(period == null ? null : period.getId(), id);
    }

    private void consumePosting(
        Listing listing,
        String landlordId,
        CurrentSubscriptionResponse current
    ) {
        String periodId = current.currentPeriod() == null ? null : current.currentPeriod().id();
        if (
            Boolean.TRUE.equals(listing.getPostingQuotaConsumed()) &&
            samePeriod(listing.getPostingQuotaPeriod(), periodId)
        ) {
            return;
        }

        long used = repository.findByProperty_Landlord_Id(landlordId)
            .stream()
            .filter(
                l -> Boolean.TRUE.equals(l.getPostingQuotaConsumed()) && samePeriod(l.getPostingQuotaPeriod(), periodId)
            )
            .count();
        Integer limit = current.rights().maxListings();
        if (limit != null && used >= limit) {
            throw new AppException(ErrorCode.QUOTA_EXCEEDED);
        }

        listing.setPostingQuotaPeriod(periodId == null ? null : periods.getReferenceById(periodId));
        listing.setPostingQuotaConsumed(true);
    }

    private void selectPackagePriority(
        Listing listing,
        CurrentSubscriptionResponse current,
        int level
    ) {
        if (level > 0 && Boolean.TRUE.equals(listing.getPrioritySuppressed())) {
            throw new AppException(ErrorCode.LISTING_PRIORITY_SUPPRESSED);
        }

        if (level < 0 || level > 2) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        if (level == 0 || (level == 1 && current.rights().defaultPriorityLevel() == 1)) {
            clearSelection(listing);
            return;
        }

        if (!current.canSubmitListings() || current.currentPeriod() == null) {
            throw new AppException(ErrorCode.NO_ACTIVE_SUBSCRIPTION);
        }

        String periodId = current.currentPeriod().id();
        var period = periods.getReferenceById(periodId);
        int consumed = samePeriod(listing.getPriorityQuotaPeriod(), periodId) ? listing.getConsumedPriorityLevels() : 0;
        if ((consumed & level) == 0) {
            long used = repository.findByProperty_Landlord_Id(listing.getProperty().getLandlord().getId())
                .stream()
                .filter(
                    l -> samePeriod(l.getPriorityQuotaPeriod(), periodId) &&
                        (l.getConsumedPriorityLevels() & level) != 0
                )
                .count();
            int limit = level == 2 ? current.rights().highPrioritySlots() : current.rights().lowPrioritySlots();
            if (used >= limit) {
                throw new AppException(ErrorCode.PRIORITY_SLOTS_EXCEEDED);
            }
        }

        listing.setPriorityQuotaPeriod(period);
        listing.setConsumedPriorityLevels(consumed | level);
        listing.setServiceSubscriptionPeriod(period);
        listing.setPackagePriorityLevel(level);
    }

    private boolean holdsQuota(Listing listing, LocalDateTime time) {
        return (listing.getStatus() == ListingStatus.PENDING &&
            listing.getPendingExpiresAt() != null &&
            time.isBefore(listing.getPendingExpiresAt())) || published(listing, time);
    }

    private boolean published(Listing listing, LocalDateTime time) {
        return listing.getProperty().getLandlord().getStatus() == UserStatus.ACTIVE &&
            listing.getStatus() == ListingStatus.PUBLISHED &&
            listing.getExpiresAt() != null &&
            time.isBefore(listing.getExpiresAt());
    }

    @Override
    @Transactional
    public ListingResponse updateContent(
        String landlordId,
        String id,
        ListingContentRequest request
    ) {
        lockOwner(landlordId);
        var listing = findOwned(landlordId, id);
        // Editing a live/pending listing must not bypass the content that the admin reviews.
        if (holdsQuota(listing, now())) {
            throw new AppException(ErrorCode.INVALID_LISTING_STATUS);
        }

        listing.setTitle(request.title().trim());
        listing.setDescription(request.description());
        return response(repository.saveAndFlush(listing));
    }

    @Override
    @Transactional
    public ListingResponse submit(String landlordId, String id) {
        lockOwner(landlordId);
        var listing = findOwned(landlordId, id);
        LocalDateTime time = now();
        if (holdsQuota(listing, time)) {
            throw new AppException(ErrorCode.INVALID_LISTING_STATUS);
        }

        listing.setInitialReview(false);
        boosts.findByListing_IdAndActiveTrue(id).ifPresent(a -> a.setActive(false));
        submit(listing, landlordId, time);
        return response(repository.saveAndFlush(listing));
    }

    private User admin(String id) {
        User user = userRepository.findById(id).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.USER_INACTIVE);
        }

        return user;
    }

    private Listing pendingForAdmin(String id) {
        String ownerId = repository.findLandlordIdById(id)
            .orElseThrow(() -> new AppException(ErrorCode.LISTING_NOT_FOUND));
        lockOwner(ownerId);
        var listing = findOwned(ownerId, id);
        if (
            listing.getStatus() != ListingStatus.PENDING ||
                listing.getPendingExpiresAt() == null ||
            !now().isBefore(listing.getPendingExpiresAt())
        ) {
            throw new AppException(ErrorCode.LISTING_NOT_PENDING);
        }

        return listing;
    }

    @Override
    @Transactional
    public ListingResponse approve(String adminId, String id) {
        User admin = admin(adminId);
        var listing = pendingForAdmin(id);
        LocalDateTime time = now();
        checkQuota(listing, listing.getProperty().getLandlord().getId(), time);
        listing.setStatus(ListingStatus.PUBLISHED);
        listing.setInitialReview(false);
        listing.setApprovedBy(admin);
        listing.setApprovedAt(time);
        listing.setPublishedAt(time);
        listing.setExpiresAt(time.plusMonths(1));
        listing.setRejectionReason(null);
        repository.saveAndFlush(listing);
        listing.setPriorityLevel(response(listing).priorityLevel());
        notifications.enqueue(
            listing.getProperty().getLandlord().getId(),
            NotificationType.SYSTEM,
            "Tin đăng đã được duyệt",
            "Tin đăng “" + listing.getTitle() + "” đã được xuất bản.",
            "LISTING",
            id
        );
        return response(repository.saveAndFlush(listing));
    }

    @Override
    @Transactional
    public ListingResponse reject(
        String adminId,
        String id,
        String reason
    ) {
        admin(adminId);
        var listing = pendingForAdmin(id);
        listing.setStatus(ListingStatus.REJECTED);
        listing.setRejectionReason(reason.trim());
        if (Boolean.TRUE.equals(listing.getInitialReview()) && listing.getPublishedAt() == null) {
            listing.setPostingQuotaConsumed(false);
            listing.setPostingQuotaPeriod(null);
            listing.setConsumedPriorityLevels(0);
            listing.setPriorityQuotaPeriod(null);
            boosts.deleteAll(boosts.findAllByListing_Id(id));
        } else {
            boosts.findByListing_IdAndActiveTrue(id).ifPresent(a -> a.setActive(false));
        }

        listing.setInitialReview(false);
        listing.setPriorityLevel(0);
        clearSelection(listing);
        notifications.enqueue(
            listing.getProperty().getLandlord().getId(),
            NotificationType.SYSTEM,
            "Tin đăng cần chỉnh sửa",
            "Tin đăng “" + listing.getTitle() + "” bị từ chối. Vui lòng xem lý do trong quản lý tin đăng.",
            "LISTING",
            id
        );
        return response(repository.saveAndFlush(listing));
    }

    @Override
    @Transactional
    public ListingResponse hide(String landlordId, String id) {
        lockOwner(landlordId);
        var listing = findOwned(landlordId, id);
        listing.setStatus(ListingStatus.HIDDEN);
        listing.setInitialReview(false);
        boosts.findByListing_IdAndActiveTrue(id).ifPresent(a -> a.setActive(false));
        listing.setPriorityLevel(0);
        clearSelection(listing);
        return response(repository.saveAndFlush(listing));
    }

    @Override
    @Transactional
    public ListingResponse setPriority(
        String landlordId,
        String id,
        int level
    ) {
        lockOwner(landlordId);
        var listing = findOwned(landlordId, id);
        if (level < 0 || level > 2) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        LocalDateTime time = now();
        if (level == 0) {
            clearSelection(listing);
        } else {
            if (!published(listing, time)) {
                throw new AppException(ErrorCode.INVALID_LISTING_STATUS);
            }

            var current = subscriptions.getCurrent(landlordId);
            if (!current.canSubmitListings() || current.currentPeriod() == null) {
                throw new AppException(ErrorCode.NO_ACTIVE_SUBSCRIPTION);
            }

            selectPackagePriority(listing, current, level);
        }

        repository.saveAndFlush(listing);
        listing.setPriorityLevel(response(listing).priorityLevel());
        return response(repository.saveAndFlush(listing));
    }

    private void clearSelection(Listing listing) {
        listing.setPackagePriorityLevel(0);
        listing.setServiceSubscriptionPeriod(null);
    }

    @Override
    public PageResponse<ListingResponse> getPublished(int page, int size) {
        LocalDateTime time = now();
        return page(repository.findPublished(time, PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100))), time);
    }

    @Override
    public PageResponse<ListingResponse> getPublishedByLandlord(String landlordId, int page, int size) {
        LocalDateTime time = now();
        return page(
            repository.findPublishedByLandlord(
                landlordId,
                time,
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 50))
            ),
            time
        );
    }

    @Override
    public PageResponse<ListingResponse> searchPublished(
        int page,
        int size,
        ListingSearchRequest request
    ) {
        if (page < 0 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        return searchPublished(request, PageRequest.of(page, size));
    }

    @Override
    public List<ListingResponse> searchPublishedMap(ListingSearchRequest request) {
        return searchPublished(request, Pageable.unpaged()).getData()
            .stream()
            .filter(listing -> listing.property().latitude() != null && listing.property().longitude() != null)
            .toList();
    }

    @Override
    public List<ListingResponse> searchCandidates(ListingSearchRequest request) {
        return searchPublished(request, Pageable.unpaged()).getData();
    }

    @Override
    public List<ListingPriceStatisticsResponse> priceStatistics(
        String provinceId,
        String wardId
    ) {
        provinceId = blankToNull(provinceId);
        wardId = blankToNull(wardId);
        if (provinceId == null && wardId != null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        return provinceId == null ? repository.priceStatisticsByProvince(now())
            : repository.priceStatisticsByWard(now(), provinceId, wardId);
    }

    private PageResponse<ListingResponse> searchPublished(ListingSearchRequest request, Pageable pageable) {
        if (
            (request.minArea() != null &&
                request.maxArea() != null &&
                request.minArea().compareTo(request.maxArea()) > 0) ||
            (request.minFloor() != null && request.maxFloor() != null && request.minFloor() > request.maxFloor())
        ) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        validateLocationSearch(request);
        if (
            (request.minPrice() != null && request.minPrice().signum() < 0) ||
            (request.maxPrice() != null && request.maxPrice().signum() < 0) ||
            (request.minPrice() != null &&
                    request.maxPrice() != null &&
                    request.minPrice().compareTo(request.maxPrice()) > 0)
        ) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        var names = request.amenityNames() == null ? List.<String>of()
            : request.amenityNames()
                .stream()
                .filter(name -> name != null && !name.isBlank())
                .map(name -> name.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        LocalDateTime time = now();
        return page(
            repository.searchPublished(
                time,
                blankToNull(request.roomTypeName()),
                blankToNull(request.provinceId()),
                blankToNull(request.wardId()),
                request.rentalStatus(),
                request.minPrice(),
                request.maxPrice(),
                names.isEmpty() ? List.of("") : names,
                names.size(),
                request.latitude(),
                request.longitude(),
                request.radiusKm(),
                request.south(),
                request.north(),
                request.west(),
                request.east(),
                pageable
            ),
            time
        );
    }

    private void validateLocationSearch(ListingSearchRequest request) {
        boolean radius = request.latitude() != null || request.longitude() != null || request.radiusKm() != null;
        boolean bounds = request.south() != null ||
            request.north() != null ||
            request.west() != null ||
            request.east() != null;
        if (radius && (request.latitude() == null || request.longitude() == null || request.radiusKm() == null)) {
            throw new AppException(
                ErrorCode.INVALID_REQUEST,
                "Tìm theo bán kính cần đủ latitude, longitude và radiusKm"
            );
        }

        if (
            bounds &&
            (request.south() == null || request.north() == null || request.west() == null || request.east() == null)
        ) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Khung bản đồ cần đủ south, north, west và east");
        }

        if (
            (radius &&
                (request.radiusKm().signum() <= 0 ||
                    request.latitude().abs().compareTo(BigDecimal.valueOf(90)) > 0 ||
                    request.longitude().abs().compareTo(BigDecimal.valueOf(180)) > 0)) ||
            (bounds &&
                    (request.south().compareTo(request.north()) > 0 ||
                        request.south().abs().compareTo(BigDecimal.valueOf(90)) > 0 ||
                        request.north().abs().compareTo(BigDecimal.valueOf(90)) > 0 ||
                        request.west().abs().compareTo(BigDecimal.valueOf(180)) > 0 ||
                        request.east().abs().compareTo(BigDecimal.valueOf(180)) > 0))
        ) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Phạm vi tìm kiếm vị trí không hợp lệ");
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    public PageResponse<ListingResponse> getAllForAdmin(
        int page,
        int size,
        ListingStatus status
    ) {
        var pageable = pageable(page, size);
        LocalDateTime time = now();
        return page(repository.findForAdmin(status == null ? null : status.name(), time, pageable), time);
    }

    @Override
    public ListingResponse getPublishedById(String id) {
        var listing = repository.findById(id).orElseThrow(() -> new AppException(ErrorCode.LISTING_NOT_FOUND));
        if (!published(listing, now())) {
            throw new AppException(ErrorCode.LISTING_NOT_FOUND);
        }

        return response(listing);
    }

    @Override
    public ListingResponse getByIdForAdmin(String id) {
        var listing = repository.findById(id).orElseThrow(() -> new AppException(ErrorCode.LISTING_NOT_FOUND));
        return response(listing);
    }

    @Override
    public PageResponse<ListingResponse> getMine(
        String landlordId,
        int page,
        int size
    ) {
        return page(repository.findByProperty_Landlord_Id(landlordId, pageable(page, size)), now());
    }

    @Override
    public PageResponse<ListingResponse> getPending(int page, int size) {
        LocalDateTime time = now();
        return page(
            repository.findByStatusAndPendingExpiresAtGreaterThan(ListingStatus.PENDING, time, pageable(page, size)),
            time
        );
    }

    private PageRequest pageable(int page, int size) {
        return PageRequest
            .of(Math.max(page, 0), Math.clamp(size, 1, 100), Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    private PageResponse<ListingResponse> page(Page<Listing> result, LocalDateTime time) {
        return PageResponse.<ListingResponse>builder()
            .currentPage(result.getNumber())
            .pageSize(result.getSize())
            .totalPages(result.getTotalPages())
            .totalElements(result.getTotalElements())
            .data(responses(result.getContent(), time))
            .build();
    }

    private ListingResponse response(Listing listing) {
        return responses(List.of(listing), now()).getFirst();
    }

    private Map<String, ServiceSubscriptionPeriod> effectivePeriods(List<Listing> listings, LocalDateTime time) {
        Map<String, ServiceSubscriptionPeriod> result = new HashMap<>();
        var owners = listings.stream().map(l -> l.getProperty().getLandlord().getId()).distinct().toList();
        if (!owners.isEmpty()) {
            periods.findEffectivePeriods(owners, time)
                .forEach(p -> result.put(p.getSubscription().getLandlord().getId(), p));
        }

        return result;
    }

    private int selected(
        Listing listing,
        ServiceSubscriptionPeriod period,
        LocalDateTime time
    ) {
        return holdsQuota(listing, time) &&
            period != null &&
            listing.getServiceSubscriptionPeriod() != null &&
            period.getId().equals(listing.getServiceSubscriptionPeriod().getId()) ? listing.getPackagePriorityLevel()
                : 0;
    }

    private List<ListingResponse> responses(List<Listing> listings, LocalDateTime time) {
        if (listings.isEmpty()) {
            return List.of();
        }

        var activeBoosts = new HashMap<String, Integer>();
        var boostSelections = new HashMap<String, BoostAllocationResponse>();
        boosts.findSelected(listings.stream().map(Listing::getId).toList(), time).forEach(a -> {
            activeBoosts.merge(a.getListing().getId(), a.getPriorityLevel(), Math::max);
            boostSelections.put(
                a.getListing().getId(),
                new BoostAllocationResponse(
                    a.getListing().getId(),
                    a.getSubscription().getId(),
                    a.getPriorityLevel()
                )
            );
        });
        var currentPeriods = effectivePeriods(listings, time);
        var propertyIds = listings.stream().map(l -> l.getProperty().getId()).distinct().toList();
        var allRooms = roomRepository.findAllByProperty_IdIn(propertyIds);
        booking.enrich(allRooms);
        var roomIds = allRooms.stream().map(Room::getId).toList();
        var amenitiesByRoom = roomIds.isEmpty() ? Map.<String, List<RoomAmenity>>of()
            : roomAmenities.findAllWithAmenityByRoomIds(roomIds)
                .stream()
                .collect(Collectors.groupingBy(a -> a.getRoom().getId()));
        var imagesByRoom = roomIds.isEmpty() ? Map.<String, List<RoomImage>>of()
            : roomImages.findAllByRoomIds(roomIds)
                .stream()
                .collect(Collectors.groupingBy(i -> i.getRoom().getId()));
        var roomsByProperty = allRooms.stream().collect(Collectors.groupingBy(r -> r.getProperty().getId()));
        var sharedAmenities = propertyAmenities.findAllWithAmenityByPropertyIds(propertyIds)
            .stream()
            .collect(Collectors.groupingBy(a -> a.getProperty().getId()));
        var sharedImages = propertyImages.findAllByProperty_IdInOrderBySortOrderAsc(propertyIds)
            .stream()
            .collect(Collectors.groupingBy(i -> i.getProperty().getId()));
        return listings.stream().map(listing -> {
            var period = currentPeriods.get(listing.getProperty().getLandlord().getId());
            int selected = Boolean.TRUE.equals(listing.getPrioritySuppressed()) ? 0 : selected(listing, period, time);
            int priority = !published(listing, time) || Boolean.TRUE.equals(listing.getPrioritySuppressed()) ? 0
                : Math.max(
                    activeBoosts.getOrDefault(listing.getId(), 0),
                    Math.max(selected, period == null ? 0 : period.getDefaultPriorityLevelSnapshot())
                );
            String propertyId = listing.getProperty().getId();
            var roomResponses = roomsByProperty.getOrDefault(propertyId, List.of())
                .stream()
                .sorted(Comparator.comparing(Room::getRoomNumber))
                .map(
                    room -> roomMapper.toResponse(
                        room,
                        amenitiesByRoom.getOrDefault(room.getId(), List.of()),
                        imagesByRoom.getOrDefault(room.getId(), List.of())
                    )
                )
                .toList();
            return mapper.toResponse(
                listing,
                priority,
                selected,
                propertyMapper.toResponse(
                    listing.getProperty(),
                    sharedAmenities.getOrDefault(propertyId, List.of()),
                    sharedImages.getOrDefault(propertyId, List.of()),
                    roomResponses
                ),
                boostSelections.get(listing.getId())
            );
        }).toList();
    }

    @Override
    @Transactional
    public void refreshOwner(String landlordId) {
        userRepository.findByIdForUpdate(landlordId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        subscriptions.synchronizeOwner(landlordId);
        LocalDateTime time = now();
        var listings = repository.findByProperty_Landlord_Id(landlordId);
        var currentPeriods = effectivePeriods(listings, time);
        for (var listing : listings) {
            if (
                (listing.getStatus() == ListingStatus.PENDING &&
                    listing.getPendingExpiresAt() != null &&
                    !time.isBefore(listing.getPendingExpiresAt())) ||
                (listing.getStatus() == ListingStatus.PUBLISHED && !time.isBefore(listing.getExpiresAt()))
            ) {
                listing.setStatus(ListingStatus.EXPIRED);
                listing.setInitialReview(false);
            }

            if (selected(listing, currentPeriods.get(landlordId), time) == 0) {
                clearSelection(listing);
            }
        }

        boosts.findStale(landlordId, time).forEach(a -> a.setActive(false));
        boosts.flush();
        var effective = responses(listings, time);
        for (int i = 0; i < listings.size(); i++) {
            listings.get(i).setPriorityLevel(effective.get(i).priorityLevel());
        }

        repository.flush();
    }

    @Transactional(readOnly = true)
    @Override
    public PageResponse<ListingResponse> toPublishedPage(Page<Listing> result) {
        return page(result, now());
    }
}
