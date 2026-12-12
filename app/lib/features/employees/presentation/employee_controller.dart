import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/paged_list_state.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/employees/data/employee_api.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';

class EmployeeFilter {
  final String? status;
  final String query;

  const EmployeeFilter({this.status, this.query = ''});

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is EmployeeFilter && status == other.status && query == other.query;

  @override
  int get hashCode => Object.hash(status, query);
}

class EmployeeFilterNotifier extends Notifier<EmployeeFilter> {
  @override
  EmployeeFilter build() => const EmployeeFilter();

  void setStatus(String? status) {
    state = EmployeeFilter(status: status, query: state.query);
  }

  void setQuery(String query) {
    state = EmployeeFilter(status: state.status, query: query);
  }
}

final employeeFilterProvider =
    NotifierProvider<EmployeeFilterNotifier, EmployeeFilter>(
      EmployeeFilterNotifier.new,
    );

final employeeDirectoryProvider = FutureProvider<List<EmployeeSummary>>((
  ref,
) async {
  final auth = ref.watch(authControllerProvider);
  if (auth.status != AuthStatus.authenticated || auth.user?.isPm != true) {
    return const [];
  }
  final filter = ref.watch(employeeFilterProvider);
  final api = ref.read(employeeApiProvider);
  final all = <EmployeeSummary>[];
  var page = 0;
  while (true) {
    final res = await api.listEmployees(
      status: filter.status,
      query: filter.query,
      page: page,
      size: 100,
    );
    all.addAll(res.items);
    if (page + 1 >= res.totalPages || res.items.isEmpty) {
      break;
    }
    page++;
  }
  return all;
});

class EmployeesPagedNotifier
    extends AsyncNotifier<PagedListState<EmployeeSummary>> {
  static const int pageSize = 50;

  @override
  Future<PagedListState<EmployeeSummary>> build() async {
    final auth = ref.watch(authControllerProvider);
    if (auth.status != AuthStatus.authenticated || auth.user?.isPm != true) {
      return const PagedListState();
    }
    final filter = ref.watch(employeeFilterProvider);
    final res = await ref
        .read(employeeApiProvider)
        .listEmployees(
          status: filter.status,
          query: filter.query,
          page: 0,
          size: pageSize,
        );
    return PagedListState<EmployeeSummary>(
      items: res.items,
      page: res.page,
      totalElements: res.totalElements,
      totalPages: res.totalPages,
    );
  }

  Future<void> loadMore() async {
    final current = state.value;
    if (current == null || current.isLoadingMore || !current.hasMore) {
      return;
    }
    state = AsyncData(
      current.copyWith(isLoadingMore: true, clearLoadMoreError: true),
    );
    try {
      final filter = ref.read(employeeFilterProvider);
      final res = await ref
          .read(employeeApiProvider)
          .listEmployees(
            status: filter.status,
            query: filter.query,
            page: current.page + 1,
            size: pageSize,
          );
      state = AsyncData(
        current.copyWith(
          items: [...current.items, ...res.items],
          page: res.page,
          totalElements: res.totalElements,
          totalPages: res.totalPages,
          isLoadingMore: false,
        ),
      );
    } on ApiException catch (e) {
      state = AsyncData(
        current.copyWith(isLoadingMore: false, loadMoreError: e.displayMessage),
      );
    } catch (e) {
      state = AsyncData(
        current.copyWith(isLoadingMore: false, loadMoreError: e.toString()),
      );
    }
  }
}

final employeesPagedProvider =
    AsyncNotifierProvider<
      EmployeesPagedNotifier,
      PagedListState<EmployeeSummary>
    >(EmployeesPagedNotifier.new);

final myEmployeeProvider = FutureProvider<EmployeeDetail?>((ref) async {
  final auth = ref.watch(authControllerProvider);
  if (auth.status != AuthStatus.authenticated) {
    return null;
  }
  return ref.read(employeeApiProvider).getMyEmployee();
});

final employeeDetailProvider = FutureProvider.family<EmployeeDetail, String>((
  ref,
  employeeId,
) async {
  return ref.read(employeeApiProvider).getEmployee(employeeId);
});
