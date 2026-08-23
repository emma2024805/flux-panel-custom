import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Button } from '@heroui/button';
import { Alert } from '@heroui/alert';
import { Card, CardBody, CardHeader } from '@heroui/card';
import { Chip } from '@heroui/chip';
import { Divider } from '@heroui/divider';
import { Input } from '@heroui/input';
import { Modal, ModalBody, ModalContent, ModalFooter, ModalHeader } from '@heroui/modal';
import { Select, SelectItem } from '@heroui/select';
import { Spinner } from '@heroui/spinner';
import { Switch } from '@heroui/switch';
import toast from 'react-hot-toast';

import {
  createMultiTunnelDraft,
  deleteMultiTunnelDraft,
  getMultiTunnelDrafts,
  getNodeList,
  publishMultiTunnel,
  resumeMultiTunnel,
  stopMultiTunnel,
  updateMultiTunnelDraft,
  validateMultiTunnelDraft
} from '@/api';
import { DeleteIcon, EditIcon, PlusIcon } from '@/components/icons';
import type { MultiTunnelGroup, MultiTunnelGroupForm, PanelNode } from '@/types';

const createDefaultForm = (): MultiTunnelGroupForm => ({
  name: '',
  strategy: 'round_robin',
  protocol: 'tls',
  flow: 2,
  trafficRatio: 1,
  tcpListenAddr: '[::]',
  udpListenAddr: '[::]',
  gatewayNodeId: null,
  directEntryPool: true,
  entryNodeIds: [],
  exitNodeIds: []
});

const strategyLabels: Record<MultiTunnelGroupForm['strategy'], string> = {
  failover: '主备切换',
  round_robin: '轮询',
  weighted: '权重'
};

const selectionToIds = (keys: any): number[] => {
  if (keys === 'all') return [];
  return Array.from(keys as Set<string>)
    .map(key => Number(key))
    .filter(Number.isFinite);
};

export default function MultiTunnelPage() {
  const navigate = useNavigate();
  const [groups, setGroups] = useState<MultiTunnelGroup[]>([]);
  const [nodes, setNodes] = useState<PanelNode[]>([]);
  const [loading, setLoading] = useState(true);
  const [formOpen, setFormOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [checkingId, setCheckingId] = useState<number | null>(null);
  const [publishingId, setPublishingId] = useState<number | null>(null);
  const [stoppingId, setStoppingId] = useState<number | null>(null);
  const [form, setForm] = useState<MultiTunnelGroupForm>(createDefaultForm);
  const [deleteTarget, setDeleteTarget] = useState<MultiTunnelGroup | null>(null);
  const [deleting, setDeleting] = useState(false);

  useEffect(() => {
    loadData();
  }, []);

  const loadData = async () => {
    setLoading(true);
    try {
      const [groupResponse, nodeResponse] = await Promise.all([
        getMultiTunnelDrafts(),
        getNodeList()
      ]);

      if (groupResponse.code !== 0) {
        throw new Error(groupResponse.msg || '获取多入口/出口草稿失败');
      }
      if (nodeResponse.code !== 0) {
        throw new Error(nodeResponse.msg || '获取节点列表失败');
      }

      setGroups(Array.isArray(groupResponse.data) ? groupResponse.data : []);
      setNodes(Array.isArray(nodeResponse.data) ? nodeResponse.data : []);
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '加载失败');
    } finally {
      setLoading(false);
    }
  };

  const openCreate = () => {
    setForm(createDefaultForm());
    setFormOpen(true);
  };

  const sanitizeNodeIds = (nodeIds: number[]) => {
    const availableNodeIds = new Set(nodes.map(node => Number(node.id)));
    return Array.from(new Set(nodeIds.filter(nodeId => availableNodeIds.has(Number(nodeId)))));
  };

  const openEdit = (group: MultiTunnelGroup) => {
    setForm({
      id: group.id,
      name: group.name,
      strategy: group.strategy,
      protocol: group.protocol,
      flow: group.flow,
      trafficRatio: Number(group.trafficRatio),
      tcpListenAddr: group.tcpListenAddr,
      udpListenAddr: group.udpListenAddr,
      gatewayNodeId: group.gatewayNodeId,
      directEntryPool: Boolean(group.directEntryPool),
      entryNodeIds: sanitizeNodeIds(group.entries.map(endpoint => endpoint.nodeId)),
      exitNodeIds: sanitizeNodeIds(group.exits.map(endpoint => endpoint.nodeId))
    });
    setFormOpen(true);
  };

  const validateForm = (draft: MultiTunnelGroupForm): boolean => {
    if (!draft.name.trim()) {
      toast.error('请输入方案名称');
      return false;
    }
    if (!draft.directEntryPool && !draft.gatewayNodeId) {
      toast.error('请选择统一接入节点');
      return false;
    }
    if (draft.entryNodeIds.length === 0) {
      toast.error('至少选择一个入口节点');
      return false;
    }
    if (draft.exitNodeIds.length === 0) {
      toast.error('至少选择一个出口节点');
      return false;
    }
    if (draft.entryNodeIds.some(nodeId => draft.exitNodeIds.includes(nodeId))) {
      toast.error('同一个节点不能同时作为入口和出口');
      return false;
    }
    if (draft.trafficRatio < 0.1 || draft.trafficRatio > 100) {
      toast.error('流量倍率必须在 0.1 到 100 之间');
      return false;
    }
    return true;
  };

  const handleSave = async () => {
    const normalizedForm = {
      ...form,
      entryNodeIds: sanitizeNodeIds(form.entryNodeIds),
      exitNodeIds: sanitizeNodeIds(form.exitNodeIds)
    };
    if (!validateForm(normalizedForm)) return;

    setSaving(true);
    try {
      const payload = {
        ...normalizedForm,
        name: normalizedForm.name.trim(),
        tcpListenAddr: normalizedForm.tcpListenAddr.trim(),
        udpListenAddr: normalizedForm.udpListenAddr.trim()
      };
      const response = form.id
        ? await updateMultiTunnelDraft(payload)
        : await createMultiTunnelDraft(payload);

      if (response.code !== 0) {
        throw new Error(response.msg || '保存失败');
      }

      toast.success(response.data || '草稿已保存');
      setFormOpen(false);
      await loadData();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '保存失败');
    } finally {
      setSaving(false);
    }
  };

  const groupToPayload = (group: MultiTunnelGroup): MultiTunnelGroupForm => ({
    id: group.id,
    name: group.name,
    strategy: group.strategy,
    protocol: group.protocol,
    flow: group.flow,
    trafficRatio: Number(group.trafficRatio),
    tcpListenAddr: group.tcpListenAddr,
    udpListenAddr: group.udpListenAddr,
    gatewayNodeId: group.gatewayNodeId,
    directEntryPool: Boolean(group.directEntryPool),
    entryNodeIds: group.entries.map(endpoint => endpoint.nodeId),
    exitNodeIds: group.exits.map(endpoint => endpoint.nodeId)
  });

  const handleCheck = async (group: MultiTunnelGroup) => {
    setCheckingId(group.id);
    try {
      const response = await validateMultiTunnelDraft(groupToPayload(group));
      if (response.code !== 0) {
        throw new Error(response.msg || '校验失败');
      }
      toast.success(response.data?.message || '草稿校验通过');
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '校验失败');
    } finally {
      setCheckingId(null);
    }
  };

  const handleDelete = async () => {
    if (!deleteTarget) return;

    setDeleting(true);
    try {
      const response = await deleteMultiTunnelDraft(deleteTarget.id);
      if (response.code !== 0) {
        throw new Error(response.msg || '删除失败');
      }
      toast.success(response.data || '草稿已删除');
      setDeleteTarget(null);
      await loadData();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '删除失败');
    } finally {
      setDeleting(false);
    }
  };

  const handlePublish = async (group: MultiTunnelGroup) => {
    setPublishingId(group.id);
    try {
      const response = await publishMultiTunnel(group.id);
      if (response.code !== 0) {
        throw new Error(response.msg || '发布失败');
      }
      toast.success(response.data?.message || '方案已发布');
      await loadData();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '发布失败');
    } finally {
      setPublishingId(null);
    }
  };

  const handleStop = async (group: MultiTunnelGroup) => {
    setStoppingId(group.id);
    try {
      const response = await stopMultiTunnel(group.id);
      if (response.code !== 0) {
        throw new Error(response.msg || '停止发布失败');
      }
      toast.success(response.data || '方案已停止发布');
      await loadData();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '停止发布失败');
    } finally {
      setStoppingId(null);
    }
  };

  const handleResume = async (group: MultiTunnelGroup) => {
    setStoppingId(group.id);
    try {
      const response = await resumeMultiTunnel(group.id);
      if (response.code !== 0) {
        throw new Error(response.msg || '恢复发布失败');
      }
      toast.success(response.data || '方案已恢复发布');
      await loadData();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : '恢复发布失败');
    } finally {
      setStoppingId(null);
    }
  };

  const renderEndpoints = (endpoints: MultiTunnelGroup['entries']) => (
    <div className="flex flex-wrap gap-1.5 min-h-6">
      {endpoints.map(endpoint => (
        <Chip
          key={endpoint.id}
          size="sm"
          variant="flat"
          color={endpoint.connectedToCurrentPanel ? 'success' : 'danger'}
          className="max-w-full"
        >
          <span className="truncate">
            {endpoint.nodeName} · {endpoint.connectedToCurrentPanel ? '已连新站' : '未连新站'}
          </span>
        </Chip>
      ))}
    </div>
  );

  const editingGroup = form.id ? groups.find(group => group.id === form.id) : undefined;
  const editingExistingTopology = Boolean(editingGroup?.tunnelId);
  const editingPublishedTopology = editingGroup?.status === 1;
  const editingStoppedTopology = editingGroup?.status === 2;

  if (loading) {
    return (
      <div className="flex h-64 items-center justify-center">
        <Spinner size="sm" />
      </div>
    );
  }

  return (
    <div className="px-3 py-6 lg:px-6">
      <div className="mb-5 flex items-center justify-between gap-3">
        <div className="flex items-center gap-2 min-w-0">
          <h2 className="text-lg font-semibold text-foreground truncate">多入口 / 多出口</h2>
          <Chip color="primary" variant="flat" size="sm">测试新站</Chip>
        </div>
        <Button
          color="primary"
          size="sm"
          startContent={<PlusIcon className="h-4 w-4" />}
          onPress={openCreate}
        >
          新增方案
        </Button>
      </div>

      <Alert
        className="mb-4"
        color="primary"
        variant="flat"
        title="换方案自动处理，调整节点需先停止"
      >
        单条转发换方案时会自动暂停、切换并恢复。调整入口或出口时，先停止方案，保存节点后再恢复；原转发编号、端口和权限都保留。
      </Alert>

      {groups.length === 0 ? (
        <div className="flex min-h-56 items-center justify-center border border-dashed border-divider bg-content1">
          <Button color="primary" variant="flat" onPress={openCreate}>新增第一个草稿</Button>
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-4 xl:grid-cols-2">
          {groups.map(group => (
            <Card key={group.id} className="border border-divider shadow-sm">
              <CardHeader className="flex items-start justify-between gap-3 pb-2">
                <div className="min-w-0">
                  <h3 className="truncate text-sm font-semibold">{group.name}</h3>
                  <div className="mt-1 flex items-center gap-1.5">
                    <Chip size="sm" variant="flat" color={group.status === 1 ? 'success' : 'warning'}>
                      {group.status === 1 ? '已发布' : group.status === 2 ? '已停止发布' : '草稿 · 未发布'}
                    </Chip>
                    <Chip size="sm" variant="flat" color={group.runtimeReady ? 'success' : 'danger'}>
                      {group.runtimeReady ? '节点就绪' : '节点未就绪'}
                    </Chip>
                    <Chip size="sm" variant="flat" color="primary">
                      {strategyLabels[group.strategy]}
                    </Chip>
                    <Chip size="sm" variant="flat">{group.protocol.toUpperCase()}</Chip>
                  </div>
                </div>
                <div className="flex items-center gap-1">
                  <Button
                    size="sm"
                    variant="flat"
                    onPress={() => handleCheck(group)}
                    isLoading={checkingId === group.id}
                    isDisabled={group.status === 1}
                  >
                    校验
                  </Button>
                  {group.status === 1 ? (
                    <>
                      <Button
                        size="sm"
                        color="primary"
                        variant="flat"
                        onPress={() => navigate('/forward')}
                      >
                        新增转发
                      </Button>
                      <Button
                        size="sm"
                        color="warning"
                        variant="flat"
                        onPress={() => handleStop(group)}
                        isLoading={stoppingId === group.id}
                      >
                        停止并维护
                      </Button>
                    </>
                  ) : group.status === 2 ? (
                    <Button
                      size="sm"
                      color="success"
                      variant="flat"
                      onPress={() => handleResume(group)}
                      isLoading={stoppingId === group.id}
                      isDisabled={!group.runtimeReady}
                    >
                      恢复发布
                    </Button>
                  ) : (
                    <Button
                      size="sm"
                      color="success"
                      variant="flat"
                      onPress={() => handlePublish(group)}
                      isLoading={publishingId === group.id}
                      isDisabled={!group.runtimeReady}
                    >
                      发布
                    </Button>
                  )}
                  <Button
                    isIconOnly
                    size="sm"
                    color="primary"
                    variant="flat"
                    title={group.status === 1 ? '请先停止方案，再调整入口/出口' : group.tunnelId ? '调整入口/出口' : '编辑草稿'}
                    onPress={() => openEdit(group)}
                    isDisabled={group.status === 1}
                  >
                    <EditIcon className="h-4 w-4" />
                  </Button>
                  <Button
                    isIconOnly
                    size="sm"
                    color="danger"
                    variant="flat"
                    title="删除草稿"
                    onPress={() => setDeleteTarget(group)}
                    isDisabled={Boolean(group.tunnelId)}
                  >
                    <DeleteIcon className="h-4 w-4" />
                  </Button>
                </div>
              </CardHeader>
              <CardBody className="gap-3 pt-1">
                <Divider />
                <div className="grid grid-cols-[72px_minmax(0,1fr)] items-start gap-2 text-sm">
                  <span className="text-default-500">接入方式</span>
                  {group.directEntryPool ? (
                    <div className="flex flex-wrap items-center gap-2">
                      <Chip size="sm" variant="flat" color="primary" className="w-fit max-w-full">
                        直连入口池 · 域名仅下发配置
                      </Chip>
                      {group.strategy === 'failover' && (
                        <Chip size="sm" variant="flat" color="warning">
                          当前主备模式，不会轮换
                        </Chip>
                      )}
                    </div>
                  ) : (
                    <Chip
                      size="sm"
                      variant="flat"
                      color={group.gateway.connectedToCurrentPanel ? 'success' : 'danger'}
                      className="w-fit max-w-full"
                    >
                      <span className="truncate">
                        统一接入 {group.gateway.nodeName} · {group.gateway.connectedToCurrentPanel ? '已连新站' : '未连新站'}
                      </span>
                    </Chip>
                  )}
                  <span className="text-default-500">入口节点</span>
                  {renderEndpoints(group.entries)}
                  <span className="text-default-500">出口节点</span>
                  {renderEndpoints(group.exits)}
                </div>
                <Divider />
                <div className="grid grid-cols-2 gap-x-4 gap-y-2 text-xs sm:grid-cols-4">
                  <div>
                    <span className="block text-default-500">流量计算</span>
                    <span className="font-medium">{group.flow === 1 ? '单向' : '双向'}</span>
                  </div>
                  <div>
                    <span className="block text-default-500">倍率</span>
                    <span className="font-medium">{group.trafficRatio}x</span>
                  </div>
                  <div className="min-w-0">
                    <span className="block text-default-500">TCP监听</span>
                    <span className="block truncate font-mono font-medium">{group.tcpListenAddr}</span>
                  </div>
                  <div className="min-w-0">
                    <span className="block text-default-500">UDP监听</span>
                    <span className="block truncate font-mono font-medium">{group.udpListenAddr}</span>
                  </div>
                </div>
              </CardBody>
            </Card>
          ))}
        </div>
      )}

      <Modal
        isOpen={formOpen}
        onClose={() => setFormOpen(false)}
        size="4xl"
        scrollBehavior="inside"
        placement="center"
      >
        <ModalContent>
          <ModalHeader>
            {editingExistingTopology ? '调整入口/出口' : form.id ? '编辑多入口/出口草稿' : '新建多入口/出口草稿'}
          </ModalHeader>
          <ModalBody>
            {editingStoppedTopology && (
              <Alert color="primary" variant="flat" title="方案当前处于维护停止状态">
                保存这里只更新节点清单。点击“恢复发布”后，系统会按新入口/出口重新下发现有转发，编号、端口和原启停状态保持不变。
              </Alert>
            )}
            {editingPublishedTopology && (
              <Alert color="warning" variant="flat" title="请先停止方案">
                发布中的方案不能直接调整节点，关闭窗口后先点击“停止并维护”。
              </Alert>
            )}
            <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
              <Input
                label="方案名称"
                value={form.name}
                onChange={event => setForm(previous => ({ ...previous, name: event.target.value }))}
                isRequired
                isDisabled={editingExistingTopology}
              />
              <Select
                label="统一接入节点"
                placeholder={form.directEntryPool ? '直连入口池模式不需要统一接入' : '选择对外提供转发端口的节点'}
                selectedKeys={form.gatewayNodeId ? [form.gatewayNodeId.toString()] : []}
                onSelectionChange={keys => {
                  const nodeId = Number(Array.from(keys)[0]);
                  setForm(previous => ({ ...previous, gatewayNodeId: Number.isFinite(nodeId) ? nodeId : null }));
                }}
                isRequired
                isDisabled={editingExistingTopology || form.directEntryPool}
              >
                {nodes.map(node => (
                  <SelectItem key={node.id.toString()} textValue={node.name}>
                    {node.name}
                  </SelectItem>
                ))}
              </Select>
              <Switch
                isSelected={form.directEntryPool}
                onValueChange={value => setForm(previous => ({
                  ...previous,
                  directEntryPool: value,
                  gatewayNodeId: value ? null : previous.gatewayNodeId
                }))}
                isDisabled={editingExistingTopology}
              >
                直连入口池（域名只拉配置，不承载业务流量）
              </Switch>
              <Select
                label="连接分配策略"
                selectedKeys={[form.strategy]}
                onSelectionChange={keys => {
                  const strategy = Array.from(keys)[0] as MultiTunnelGroupForm['strategy'];
                  if (strategy) setForm(previous => ({ ...previous, strategy }));
                }}
                isDisabled={editingPublishedTopology}
              >
                <SelectItem key="failover">主备（不轮换）</SelectItem>
                <SelectItem key="round_robin">轮询（每个新连接轮换）</SelectItem>
                <SelectItem key="weighted">权重</SelectItem>
              </Select>
              <Select
                label="入口节点"
                selectionMode="multiple"
                selectedKeys={new Set(form.entryNodeIds.map(String))}
                onSelectionChange={keys => setForm(previous => ({
                  ...previous,
                  entryNodeIds: selectionToIds(keys)
                }))}
                isRequired
                isDisabled={editingPublishedTopology}
              >
                {nodes.map(node => (
                  <SelectItem key={node.id.toString()} textValue={node.name}>
                    {node.name}
                  </SelectItem>
                ))}
              </Select>
              <Select
                label="出口节点"
                selectionMode="multiple"
                selectedKeys={new Set(form.exitNodeIds.map(String))}
                onSelectionChange={keys => setForm(previous => ({
                  ...previous,
                  exitNodeIds: selectionToIds(keys)
                }))}
                isRequired
                isDisabled={editingPublishedTopology}
              >
                {nodes.map(node => (
                  <SelectItem key={node.id.toString()} textValue={node.name}>
                    {node.name}
                  </SelectItem>
                ))}
              </Select>
              <Select
                label="协议类型"
                selectedKeys={[form.protocol]}
                onSelectionChange={keys => {
                  const protocol = Array.from(keys)[0] as string;
                  if (protocol) setForm(previous => ({ ...previous, protocol }));
                }}
                isDisabled={editingExistingTopology}
              >
                <SelectItem key="tls">TLS</SelectItem>
                <SelectItem key="wss">WSS</SelectItem>
                <SelectItem key="tcp">TCP</SelectItem>
                <SelectItem key="mtls">MTLS</SelectItem>
                <SelectItem key="mwss">MWSS</SelectItem>
                <SelectItem key="mtcp">MTCP</SelectItem>
              </Select>
              <Select
                label="流量计算"
                selectedKeys={[form.flow.toString()]}
                onSelectionChange={keys => {
                  const flow = Number(Array.from(keys)[0]);
                  if (flow) setForm(previous => ({ ...previous, flow }));
                }}
                isDisabled={editingExistingTopology}
              >
                <SelectItem key="1">单向计算</SelectItem>
                <SelectItem key="2">双向计算</SelectItem>
              </Select>
              <Input
                label="流量倍率"
                type="number"
                min="0.1"
                max="100"
                step="0.1"
                value={form.trafficRatio.toString()}
                onChange={event => setForm(previous => ({
                  ...previous,
                  trafficRatio: Number(event.target.value) || 0
                }))}
                isDisabled={editingExistingTopology}
              />
              <div />
              <Input
                label="TCP监听地址"
                value={form.tcpListenAddr}
                onChange={event => setForm(previous => ({ ...previous, tcpListenAddr: event.target.value }))}
                isRequired
                isDisabled={editingExistingTopology}
              />
              <Input
                label="UDP监听地址"
                value={form.udpListenAddr}
                onChange={event => setForm(previous => ({ ...previous, udpListenAddr: event.target.value }))}
                isRequired
                isDisabled={editingExistingTopology}
              />
            </div>
          </ModalBody>
          <ModalFooter>
            <Button variant="light" onPress={() => setFormOpen(false)}>取消</Button>
            <Button
              color="primary"
              onPress={handleSave}
              isLoading={saving}
              isDisabled={editingPublishedTopology}
            >
              {editingStoppedTopology ? '保存节点调整' : '保存草稿'}
            </Button>
          </ModalFooter>
        </ModalContent>
      </Modal>

      <Modal
        isOpen={Boolean(deleteTarget)}
        onClose={() => setDeleteTarget(null)}
        size="md"
        placement="center"
      >
        <ModalContent>
          <ModalHeader>删除草稿</ModalHeader>
          <ModalBody>
            <p className="text-sm">确定删除“{deleteTarget?.name}”吗？</p>
          </ModalBody>
          <ModalFooter>
            <Button variant="light" onPress={() => setDeleteTarget(null)}>取消</Button>
            <Button color="danger" onPress={handleDelete} isLoading={deleting}>删除</Button>
          </ModalFooter>
        </ModalContent>
      </Modal>
    </div>
  );
}
