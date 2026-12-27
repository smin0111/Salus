import React, { useEffect, useState } from 'react';
import { AlertTriangle, RefreshCcw } from 'lucide-react';
import config from '../config';
import StatsBoard, { panelStyle } from '../components/StatsBoard';
import UsageFunnel from '../components/UsageFunnel';
import usePolledPanel from '../components/usePolledPanel';

const timeFormatter = new Intl.DateTimeFormat('ko-KR', {
    month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
});

/**
 * 관리자 대시보드입니다.
 * 사용자 수, PLUS 사용자, DAU, 매출, AI 예상 비용, 일별 결제, 서버 상태를 보여 주며 60초마다 자동으로 새로 고칩니다.
 */
const Dashboard = ({ adminToken, onAuthError }) => {
    const [stats, setStats] = useState(null);
    const [loadedAt, setLoadedAt] = useState(null);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState('');

    // 통계를 불러옵니다. silent=true(자동 새로고침)면 로딩 표시 없이 조용히 갱신합니다.
    const loadStats = async ({ silent = false } = {}) => {
        if (!silent) {
            setLoading(true);
        }
        setError('');
        try {
            const response = await fetch(`${config.API_BASE_URL}/admin/dashboard/stats`, {
                headers: {
                    Authorization: `Bearer ${adminToken}`,
                },
            });

            if (response.status === 401 || response.status === 403) {
                onAuthError();
                return;
            }

            if (!response.ok) {
                setError('관리자 통계를 불러오지 못했습니다.');
                return;
            }

            const body = await response.json();
            if (!body || typeof body !== 'object') {
                setError('관리자 통계를 불러오지 못했습니다.');
                return;
            }
            setStats(body);
            setLoadedAt(Date.now());
        } catch (err) {
            setError('백엔드 서버에 연결하지 못했습니다.');
        } finally {
            if (!silent) {
                setLoading(false);
            }
        }
    };

    // 처음 열릴 때 한 번 불러오고, 60초 간격 자동 새로고침을 등록합니다(화면을 벗어나면 타이머 해제).
    useEffect(() => {
        loadStats();
        const refreshTimer = window.setInterval(() => {
            loadStats({ silent: true });
        }, 60000);

        return () => window.clearInterval(refreshTimer);
    }, [adminToken]);

    if (loading && !stats) {
        return <PanelState icon={<RefreshCcw size={24} />} title="대시보드를 불러오는 중입니다" />;
    }

    if (error && !stats) {
        return <PanelState icon={<AlertTriangle size={24} />} title={error} action={() => loadStats()} />;
    }

    return (
        <div style={{ display: 'flex', flexDirection: 'column', gap: '1.5rem' }}>
            <div className="dashboard-heading-row">
                <div>
                    <h1 style={{ fontSize: '1.8rem', marginBottom: '0.25rem' }}>대시보드</h1>
                    <p style={{ color: 'var(--text-secondary)' }}>사용자, 활동, 결제 상태를 확인합니다.</p>
                    {loadedAt && <p style={{ color: 'var(--text-secondary)', fontSize: '0.85rem' }}>마지막 갱신 {timeFormatter.format(loadedAt)}</p>}
                </div>
                <button
                    className="btn-primary"
                    onClick={() => loadStats()}
                    disabled={loading}
                    style={{ display: 'inline-flex', alignItems: 'center', gap: '8px' }}
                >
                    <RefreshCcw size={16} />
                    새로고침
                </button>
            </div>

            {error && (
                <div style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: '8px',
                    color: 'var(--danger)',
                    background: 'var(--danger-soft)',
                    border: '1px solid var(--danger)',
                    padding: '0.75rem 1rem',
                    borderRadius: '8px',
                }}>
                    <AlertTriangle size={18} />
                    <span>{error} 아래는 마지막으로 불러온 값입니다.</span>
                </div>
            )}

            <StatsBoard stats={stats} />
            <UsageFunnel adminToken={adminToken} onAuthError={onAuthError} refreshKey={loadedAt} />
            <UnconfirmedOrders adminToken={adminToken} onAuthError={onAuthError} refreshKey={loadedAt} />
        </div>
    );
};

/**
 * 결제 결과가 확정되지 않은 주문 목록입니다. 조회만 하며 결제 상태를 바꾸지 않습니다.
 * 통계가 새로 고쳐질 때(refreshKey) 함께 다시 불러오고, 조회에 실패하면 "없음"이 아니라 조회 불가로 보여 줍니다.
 */
const UnconfirmedOrders = props => {
    const { data: orders, failed } = usePolledPanel('/admin/dashboard/unconfirmed-orders', { ...props, isReadable: hasItems });

    return (
        <section style={panelStyle}>
            <h2 style={{ fontSize: '1rem', marginBottom: '0.35rem' }}>결과가 확정되지 않은 주문</h2>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.85rem', marginBottom: '0.75rem' }}>
                주문한 지 30분이 지난 건입니다. 1회 결제는 최근 7일만 보이며, 결제창만 열고 그만둔 주문도 있습니다. 결제사 관리 화면에서 주문 번호로 확인하세요.
            </p>
            {failed && <p role="alert" style={{ color: 'var(--danger)' }}>조회 불가{orders ? ' · 아래는 마지막으로 불러온 목록입니다.' : ''}</p>}
            {!failed && !orders && <p style={{ color: 'var(--text-secondary)' }}>불러오는 중입니다.</p>}
            {orders && orders.items.length === 0 && !failed && <p style={{ color: 'var(--text-secondary)' }}>해당하는 주문이 없습니다.</p>}
            {orders && orders.items.length > 0 && (
                <div style={{ overflowX: 'auto' }}>
                    <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.88rem' }}>
                        <thead>
                            <tr>{['주문 시각', '종류', '금액', '주문 번호'].map(name => (
                                <th key={name} scope="col" style={{ textAlign: 'left', padding: '0.4rem 0.75rem 0.4rem 0', color: 'var(--text-secondary)' }}>{name}</th>
                            ))}</tr>
                        </thead>
                        <tbody>
                            {orders.items.map(order => (
                                <tr key={order.paymentId} style={{ borderTop: '1px solid var(--border)' }}>
                                    <td style={cellStyle}>{String(order.orderedAt).replace('T', ' ').slice(0, 16)}</td>
                                    <td style={{ ...cellStyle, color: order.monthly ? 'var(--danger)' : 'inherit' }}>{order.monthly ? '월 결제 처리 멈춤' : '1회 결제'}</td>
                                    <td style={cellStyle}>{Number.isFinite(order.amount) ? `${order.amount.toLocaleString('ko-KR')}원` : '조회 불가'}</td>
                                    <td style={{ ...cellStyle, wordBreak: 'break-all' }}><code>{order.paymentId}</code></td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                </div>
            )}
            {orders?.truncated && <p style={{ color: 'var(--text-secondary)', fontSize: '0.85rem' }}>최근 50건만 보여 줍니다.</p>}
        </section>
    );
};

const hasItems = body => Array.isArray(body?.items);
const cellStyle = { padding: '0.45rem 0.75rem 0.45rem 0', whiteSpace: 'nowrap' };

// 로딩/오류 상태를 보여 주는 패널(action이 있으면 "다시 시도" 버튼 표시)
const PanelState = ({ icon, title, action }) => (
    <div style={{ ...panelStyle, display: 'flex', alignItems: 'center', gap: '12px' }}>
        <span style={{ color: 'var(--primary)' }}>{icon}</span>
        <strong>{title}</strong>
        {action && (
            <button className="btn-primary" onClick={action} style={{ marginLeft: 'auto' }}>
                다시 시도
            </button>
        )}
    </div>
);

export default Dashboard;
