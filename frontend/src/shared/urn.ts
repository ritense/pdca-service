/**
 * The URNs the app mints for cross-register references:
 * `urn:pdca:<component>:<resource>:<id>`, one kind per reference. The one
 * place in the frontend that formats and parses them; it mirrors the
 * backend's `PdcaUrn`. The formats are stored in the registers and never
 * change.
 *
 * A dossier URN's id is `uuid:<documentId>`, the form Open Product requires
 * of an aanvraag zaak; GZAC knows the dossier's case definition.
 */

const PREFIX = 'urn:pdca:';

const KINDS = {
  /** An inwoner as plan subject (display and verzoek data): the bsn. */
  persoon: ['brp', 'persoon'],
  /** `subject.ruimtelijkObject` of a plan about an object: the object id. */
  object: ['objecten', 'object'],
  /** `subject.klant` of a plan about an inwoner: the bsn. */
  klant: ['openklant', 'klant'],
  /** `plan.eigenaar`: the casemanager, a medewerker of Open Organisatie, by uuid. */
  medewerker: ['openorganisatie', 'medewerker'],
  /** A requested or planned instrument: the producttype code in Open Product. */
  producttype: ['openproduct', 'producttype'],
  /** `subdoel.producten`: an instrument, a product in Open Product, by uuid. */
  product: ['openproduct', 'product'],
  /** `subdoeltype.facetten`: a `doelcategorie` facet value in Open Product, by uuid. */
  facetwaarde: ['openproduct', 'facetwaarde'],
  /** `plan.contactmomenten`, `evaluatie.contactmoment`: a klantcontact in Open Klant, by uuid. */
  contactmoment: ['openklant', 'klantcontact'],
  /** `product.aanvraag_zaak_urn`, `plan.tsaverwijzing`: a GZAC dossier, `uuid:<documentId>`. */
  dossier: ['gzac', 'dossier'],
} as const;

export type UrnKind = keyof typeof KINDS;

export interface PdcaUrn {
  kind: UrnKind;
  id: string;
}

export function formatUrn(kind: UrnKind, id: string): string {
  const [component, resource] = KINDS[kind];
  return `${PREFIX}${component}:${resource}:${id}`;
}

/** Parses a URN this app minted; null for anything else (or an empty id). */
export function parseUrn(value: string | null | undefined): PdcaUrn | null {
  if (!value || !value.startsWith(PREFIX)) return null;
  const rest = value.slice(PREFIX.length);
  const first = rest.indexOf(':');
  const second = first < 0 ? -1 : rest.indexOf(':', first + 1);
  if (second < 0) return null;
  const component = rest.slice(0, first);
  const resource = rest.slice(first + 1, second);
  const id = rest.slice(second + 1);
  const kind = (Object.keys(KINDS) as UrnKind[]).find(k => KINDS[k][0] === component && KINDS[k][1] === resource);
  return kind && id ? { kind, id } : null;
}

/** The id of a URN of [kind]; null for any other value. */
function idVan(kind: UrnKind, value: string | null | undefined): string | null {
  const urn = parseUrn(value);
  return urn?.kind === kind ? urn.id : null;
}

/** The producttype code of a producttype URN; null for anything else. */
export const producttypeCode = (value: string | null | undefined) => idVan('producttype', value);

/** The facet value uuid of a facetwaarde URN (a subdoeltype's doelcategorie); null for anything else. */
export const facetwaardeUuid = (value: string | null | undefined) => idVan('facetwaarde', value);
