import React from 'react';
import { panelStyle } from './StatsBoard';
import usePolledPanel from './usePolledPanel';

const STEPS = [
    ['members', '가입'],
    ['viewed', '첫 레시피를 받음'],
    ['saved', '레시피를 저장함'],
    ['logged', '식사를 기록함'],
];
const isReadable = body => ['members', 'viewed', 'saved', 'logged', 'returned'].every(key => Number.isInteger(body?.[key]));
// 가입자가 적을 때 비율만 보면 오해하기 쉬워, 비율은 항상 인원과 함께 적습니다.
const share = (count, total) => `${count.toLocaleString('ko-KR')}명${total > 0 ? ` · ${Math.round(count / total * 100)}%` : ''}`;

/** 가입한 회원이 레시피 → 저장 → 식사 기록으로 이어졌는지 보여 주는 집계입니다. 개인별 기록이나 내용은 받지 않습니다. */
export default function UsageFunnel(props) {
    const { data, failed } = usePolledPanel('/admin/dashboard/usage-funnel', { ...props, isReadable });

    return (
        <section style={panelStyle}>
            <h2 style={{ fontSize: '1rem', marginBottom: '0.35rem' }}>가입 후 이용 흐름</h2>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.85rem', marginBottom: '0.75rem' }}>
                {data ? `${data.from}부터 ${data.to}까지 가입한 회원입니다. ` : ''}각 단계는 앞 단계를 모두 거친 회원만 세고, 다시 이용은 가입자 전체에서 셉니다. 회원이 지운 기록과 탈퇴한 회원은 빠집니다.
            </p>
            {failed && <p role="alert" style={{ color: 'var(--danger)' }}>조회 불가{data ? ' · 아래는 마지막으로 불러온 값입니다.' : ''}</p>}
            {!failed && !data && <p style={{ color: 'var(--text-secondary)' }}>불러오는 중입니다.</p>}
            {data && data.members === 0 && !failed && <p style={{ color: 'var(--text-secondary)' }}>이 기간에 가입한 회원이 없습니다.</p>}
            {data && data.members > 0 && (
                <dl style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: '0.75rem', margin: 0 }}>
                    {[...STEPS, ['returned', '7일 안에 다시 이용']].map(([key, label]) => (
                        <div key={key}>
                            <dt style={{ color: 'var(--text-secondary)', fontSize: '0.85rem' }}>{label}</dt>
                            <dd style={{ margin: 0, fontWeight: 600 }}>{key === 'members' ? share(data.members, 0) : share(data[key], data.members)}</dd>
                        </div>
                    ))}
                </dl>
            )}
        </section>
    );
}
