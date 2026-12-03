import { beforeEach, describe, expect, it, vi } from 'vitest';
import { FacettypeOntbreekt, openproduct, registers } from './api';
import { get, HttpError, listAll } from './http';

vi.mock('./http', async importOriginal => ({ ...(await importOriginal<typeof import('./http')>()), get: vi.fn(), listAll: vi.fn() }));

const getMock = vi.mocked(get);
const listAllMock = vi.mocked(listAll);

describe('registers', () => {
  beforeEach(() => {
    getMock.mockReset();
    getMock.mockResolvedValue({ naam: 'Binnenhof 1' });
  });

  it('looks up an id that is a plain path segment', async () => {
    await expect(registers.object('OBJ-1.a_b~c')).resolves.toEqual({ naam: 'Binnenhof 1' });
    expect(getMock).toHaveBeenCalledWith('/api/v1/registers/objecten/OBJ-1.a_b~c');
  });

  it.each(['obj 1', 'a/b', '..', '.', 'é', '%2e'])('answers an id the backend cannot route (%s) as not found', async id => {
    const fout = await registers.object(id).catch((e: unknown) => e);
    expect(fout).toBeInstanceOf(HttpError);
    expect((fout as HttpError).status).toBe(404);
    expect(getMock).not.toHaveBeenCalled();
  });
});

describe('openproduct.producttypen.listVoorDoelcategorieen', () => {
  const facettype = (waarden: string[], inactief: string[] = []) => ({
    uuid: 'ft', naam: 'doelcategorie',
    waarden: [...waarden.map(uuid => ({ uuid, naam: uuid, actief: true })), ...inactief.map(uuid => ({ uuid, naam: uuid, actief: false }))],
  });

  beforeEach(() => listAllMock.mockReset());

  it('lists the producttypen with any active value of the facettype doelcategorie', async () => {
    listAllMock.mockResolvedValueOnce([facettype(['w1', 'w2'], ['oud'])]).mockResolvedValueOnce([{ code: 'SCHULDHULP' }]);

    await expect(openproduct.producttypen.listVoorDoelcategorieen()).resolves.toEqual([{ code: 'SCHULDHULP' }]);

    expect(listAllMock).toHaveBeenNthCalledWith(1, '/openproduct/producttypen/api/v1/facettypen', { naam__iexact: 'doelcategorie' });
    expect(listAllMock).toHaveBeenNthCalledWith(2, '/openproduct/producttypen/api/v1/producttypen', { facetwaarden__uuid__in: 'w1,w2' });
  });

  it('is empty for a facettype without active values and fails without the facettype', async () => {
    listAllMock.mockResolvedValueOnce([facettype([], ['oud'])]);
    await expect(openproduct.producttypen.listVoorDoelcategorieen()).resolves.toEqual([]);
    expect(listAllMock).toHaveBeenCalledTimes(1);

    listAllMock.mockResolvedValueOnce([]);
    await expect(openproduct.producttypen.listVoorDoelcategorieen()).rejects.toBeInstanceOf(FacettypeOntbreekt);
  });
});
