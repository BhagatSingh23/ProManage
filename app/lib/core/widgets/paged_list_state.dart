class PagedListState<T> {
  final List<T> items;
  final int page;
  final int totalElements;
  final int totalPages;
  final bool isLoadingMore;
  final String? loadMoreError;

  const PagedListState({
    this.items = const [],
    this.page = 0,
    this.totalElements = 0,
    this.totalPages = 0,
    this.isLoadingMore = false,
    this.loadMoreError,
  });

  bool get hasMore => page + 1 < totalPages;

  PagedListState<T> copyWith({
    List<T>? items,
    int? page,
    int? totalElements,
    int? totalPages,
    bool? isLoadingMore,
    String? loadMoreError,
    bool clearLoadMoreError = false,
  }) {
    return PagedListState<T>(
      items: items ?? this.items,
      page: page ?? this.page,
      totalElements: totalElements ?? this.totalElements,
      totalPages: totalPages ?? this.totalPages,
      isLoadingMore: isLoadingMore ?? this.isLoadingMore,
      loadMoreError: clearLoadMoreError
          ? null
          : (loadMoreError ?? this.loadMoreError),
    );
  }
}
