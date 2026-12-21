import { beforeEach, describe, expect, it, vi } from 'vitest';
import { openklant, openplan, pdca } from './api';
import { laadPlanData, laadStructuur } from './usePlanData';

vi.mock('./api', () => ({
  openplan: {
    posities: { listBySubject: vi.fn() },
    doelen: { listByPositie: vi.fn() },
    subdoelen: { listByDoel: vi.fn() },
  },
  openklant: { klantcontacten: { listByPlan: vi.fn() } },
  pdca: {
    doeldetails: { listByPlan: vi.fn() },
    acties: { listByPlan: vi.fn() },
    instrumenten: { list: vi.fn() },
    contactmomentdetails: { listByPlan: vi.fn() },
    betrokkenen: { listByPlan: vi.fn() },
    evaluaties: { listByPlan: vi.fn() },
  },
}));

const PLAN = { planUuid: 'plan-1', subjectUuid: 'subject-1' };
const POSITIE = { uuid: 'positie-1', naam: 'Trede 1' };
const HOOFDDOEL = { uuid: 'doel-1', naam: 'Werk vinden', status: 'gestart' as const };
const SUBDOEL = { uuid: 'sub-1', naam: 'Cv maken', status: 'gepland' as const };

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(openplan.posities.listBySubject).mockResolvedValue([POSITIE]);
  vi.mocked(openplan.doelen.listByPositie).mockResolvedValue([HOOFDDOEL]);
  vi.mocked(openplan.subdoelen.listByDoel).mockResolvedValue([SUBDOEL]);
});

describe('laadStructuur', () => {
  it('reads the plan top-down: positie of the subject, its hoofddoel, its subdoelen', async () => {
    expect(await laadStructuur('subject-1')).toEqual({ positie: POSITIE, hoofddoel: HOOFDDOEL, subdoelen: [SUBDOEL] });
    expect(openplan.posities.listBySubject).toHaveBeenCalledWith('subject-1');
    expect(openplan.doelen.listByPositie).toHaveBeenCalledWith('positie-1');
    expect(openplan.subdoelen.listByDoel).toHaveBeenCalledWith('doel-1');
  });

  it('stops where the plan has no positie or no hoofddoel', async () => {
    vi.mocked(openplan.doelen.listByPositie).mockResolvedValue([]);
    expect(await laadStructuur('subject-1')).toEqual({ positie: POSITIE, hoofddoel: null, subdoelen: [] });
    expect(openplan.subdoelen.listByDoel).not.toHaveBeenCalled();

    vi.mocked(openplan.posities.listBySubject).mockResolvedValue([]);
    expect(await laadStructuur('subject-1')).toEqual({ positie: null, hoofddoel: null, subdoelen: [] });
  });
});

describe('laadPlanData', () => {
  it('loads only the parts asked for, each by the plan uuid', async () => {
    vi.mocked(pdca.instrumenten.list).mockResolvedValue([]);
    vi.mocked(pdca.acties.listByPlan).mockResolvedValue([]);

    const data = await laadPlanData(PLAN, ['structuur', 'instrumenten', 'acties']);

    expect(data).toEqual({ structuur: { positie: POSITIE, hoofddoel: HOOFDDOEL, subdoelen: [SUBDOEL] }, instrumenten: [], acties: [] });
    expect(pdca.instrumenten.list).toHaveBeenCalledWith('plan-1');
    expect(pdca.acties.listByPlan).toHaveBeenCalledWith('plan-1');
    expect(pdca.doeldetails.listByPlan).not.toHaveBeenCalled();
    expect(openklant.klantcontacten.listByPlan).not.toHaveBeenCalled();
  });

  it('does not read the register structure when it is not asked for', async () => {
    vi.mocked(pdca.betrokkenen.listByPlan).mockResolvedValue([]);
    await laadPlanData(PLAN, ['betrokkenen']);
    expect(openplan.posities.listBySubject).not.toHaveBeenCalled();
  });

  it('fails as a whole when one part fails', async () => {
    vi.mocked(pdca.acties.listByPlan).mockRejectedValue(new Error('weg'));
    await expect(laadPlanData(PLAN, ['structuur', 'acties'])).rejects.toThrow('weg');
  });
});
