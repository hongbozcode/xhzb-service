package com.xhzb.agent.service.impl;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.xhzb.agent.mapper.AiChatMapper;
import com.xhzb.common.core.page.TableDataInfo;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.framework.web.service.SysPermissionService;
import com.xhzb.nursing.domain.NursingLevel;
import com.xhzb.nursing.domain.NursingPlan;
import com.xhzb.nursing.domain.NursingProject;
import com.xhzb.nursing.domain.vo.NursingProjectPlanVo;
import com.xhzb.nursing.mapper.NursingProjectPlanMapper;
import com.xhzb.nursing.service.INursingLevelService;
import com.xhzb.nursing.service.INursingPlanService;
import com.xhzb.nursing.service.INursingProjectService;
import com.xhzb.system.service.ISysUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** 为客服运行提供在职用户可访问的启用护理目录。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NursingCatalogService {
    private static final int PROJECT_LIMIT = 20;
    private static final String USE_CHAT = "nursing:chat:use";
    private final AiChatMapper chats;
    private final INursingProjectService projects;
    private final INursingLevelService levels;
    private final INursingPlanService plans;
    private final NursingProjectPlanMapper assignments;
    private final ISysUserService users;
    private final SysPermissionService permissions;

    /** 只接受目录资源的固定路径和既有菜单权限。 */
    public enum Catalog {
        projects("nursing:project", "id"),
        levels("nursing:nursingLevel", "nl.id"),
        plans("nursing:nursingPlan", "id");

        private final String permission;
        private final String orderBy;

        Catalog(String permission, String orderBy) {
            this.permission = permission;
            this.orderBy = orderBy;
        }
    }

    /** 按当前账户权限查询分页后的目录条目。 */
    public TableDataInfo<Map<String, Object>> list(long actor, String runId, String traceId, Catalog catalog,
                              String name, int page, int size) {
        return audited(actor, runId, traceId, catalog, null, () -> {
            try (Page<?> pagination = PageHelper.startPage(page, size, catalog.orderBy)) {
                List<Map<String, Object>> rows = switch (catalog) {
                    case projects -> {
                        NursingProject filter = new NursingProject();
                        filter.setName(name);
                        filter.setStatus(1);
                        yield projects.selectNursingProjectList(filter).stream()
                                .map(project -> item(project.getId(), project.getName())).toList();
                    }
                    case levels -> {
                        NursingLevel filter = new NursingLevel();
                        filter.setName(name);
                        filter.setStatus(1);
                        yield levels.selectNursingLevelList(filter).stream()
                                .map(NursingCatalogService::level).toList();
                    }
                    case plans -> {
                        NursingPlan filter = new NursingPlan();
                        filter.setPlanName(name);
                        filter.setStatus(1);
                        yield plans.selectNursingPlanList(filter).stream()
                                .map(plan -> item(plan.getId(), plan.getPlanName())).toList();
                    }
                };
                TableDataInfo<Map<String, Object>> result = new TableDataInfo<>();
                result.setRows(rows);
                result.setTotal(pagination.getTotal());
                result.setCode(200);
                result.setMsg("查询成功");
                return result;
            }
        });
    }

    /** 重新读取指定条目，范围限定在启用的全机构目录。 */
    public Map<String, Object> detail(long actor, String runId, String traceId, Catalog catalog, long id) {
        return audited(actor, runId, traceId, catalog, id, () -> switch (catalog) {
            case projects -> {
                NursingProject project = projects.selectNursingProjectById(id);
                if (project == null || !enabled(project.getStatus())) {
                    throw missing();
                }
                Map<String, Object> result = item(project.getId(), project.getName());
                result.put("requirement", project.getNursingRequirement());
                result.put("price", project.getPrice());
                yield result;
            }
            case levels -> {
                NursingLevel level = levels.selectNursingLevelById(id);
                if (level == null || !enabled(level.getStatus())) {
                    throw missing();
                }
                Map<String, Object> result = level(level);
                result.put("description", level.getDescription());
                result.put("fee", level.getFee());
                yield result;
            }
            case plans -> plan(id);
        });
    }

    private Map<String, Object> plan(long id) {
        NursingPlan plan = plans.getById(id);
        if (plan == null || !enabled(plan.getStatus())) {
            throw missing();
        }
        List<NursingProjectPlanVo> links;
        try (Page<?> ignored = PageHelper.startPage(1, PROJECT_LIMIT + 1, "id")) {
            links = assignments.selectByPlanId(id);
        }
        List<NursingProjectPlanVo> displayed = links.stream().limit(PROJECT_LIMIT).toList();
        List<Long> projectIds = displayed.stream().map(link -> Long.valueOf(link.getProjectId())).distinct().toList();
        Map<Long, NursingProject> current = projectIds.isEmpty() ? Map.of() : projects.listByIds(projectIds).stream()
                .filter(project -> enabled(project.getStatus()))
                .collect(Collectors.toMap(NursingProject::getId, Function.identity()));
        List<Map<String, Object>> schedule = displayed.stream()
                .filter(link -> current.containsKey(Long.valueOf(link.getProjectId())))
                .map(link -> {
                    NursingProject project = current.get(Long.valueOf(link.getProjectId()));
                    Map<String, Object> line = item(project.getId(), project.getName());
                    line.put("cycle", link.getExecuteCycle());
                    line.put("frequency", link.getExecuteFrequency());
                    line.put("time", link.getExecuteTime());
                    return line;
                }).toList();
        Map<String, Object> result = item(id, plan.getPlanName());
        result.put("projects", schedule);
        result.put("projectsTruncated", links.size() > PROJECT_LIMIT);
        return result;
    }

    private <T> T audited(long actor, String runId, String traceId, Catalog catalog, Long id, Supplier<T> query) {
        String outcome = "failed";
        try {
            var run = chats.findRun(runId);
            // 认证来自请求令牌，并核对运行归属、活动槽及追踪标识。
            if (run == null || !Objects.equals(traceId, run.getTraceId())
                    || run.getOwnerUserId() != actor
                    || !chats.active(run.getChatId(), actor, runId, System.currentTimeMillis())) {
                throw new ServiceException("护理目录查询权限不足", 403);
            }
            var user = users.selectUserById(actor);
            var grants = user == null ? java.util.Set.<String>of() : permissions.getMenuPermission(user);
            String grant = catalog.permission + (id == null ? ":list" : ":query");
            // 从数据库重读权限。计划详情的项目名称还需要项目查询授权。
            if (user == null || !"0".equals(user.getStatus()) || !"0".equals(user.getDelFlag())
                    || !allowed(grants, USE_CHAT) || !allowed(grants, grant)
                    || (catalog == Catalog.plans && id != null && !allowed(grants, "nursing:project:query"))) {
                throw new ServiceException("护理目录查询权限不足", 403);
            }
            T result = query.get();
            outcome = "ok";
            return result;
        } catch (ServiceException error) {
            outcome = Objects.equals(error.getCode(), 403) ? "denied" : "unavailable";
            throw error;
        } finally {
            log.info("护理目录查询 traceId={} runId={} actor={} catalog={} recordId={} outcome={}",
                    traceId, runId, actor, catalog, id, outcome);
        }
    }

    private static boolean allowed(java.util.Set<String> grants, String permission) {
        return grants.contains("*:*:*") || grants.contains(permission);
    }

    private static boolean enabled(Integer status) {
        return Integer.valueOf(1).equals(status);
    }

    private static ServiceException missing() {
        return new ServiceException("护理目录条目不存在或已停用", 404);
    }

    private static Map<String, Object> item(long id, String name) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", Long.toString(id));
        item.put("name", name);
        return item;
    }

    private static Map<String, Object> level(NursingLevel level) {
        Map<String, Object> result = item(level.getId(), level.getName());
        result.put("planId", Objects.toString(level.getLplanId(), null));
        return result;
    }
}
