/*
 * Copyright 2015-2026 Ritense BV, the Netherlands.
 *
 * Licensed under EUPL, Version 1.2 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://joinup.ec.europa.eu/collection/eupl/eupl-text-eupl-12
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import {describe, expect, it} from "vitest";
import {handleOperation, type HttpCall, type HttpReply} from "../../register-core/src/contract";
import {expectManifestMatchesSpec} from "../../register-core/test/manifest-support";
import {OPENORGANISATIE} from "../src/openorganisatie";
import manifest from "../manifest.json";
import pkg from "../package.json";

const UUID = "11111111-1111-1111-1111-111111111111";
const CONFIG = {openOrganisatieUrl: "http://openorganisatie.example:7506", openOrganisatieToken: "secret-token"};
const reply: HttpReply = {status: 200, headers: {"content-type": "application/json", date: "x"}, body: {}};

function call(operation: Parameters<typeof handleOperation>[1], payload: unknown) {
  const calls: HttpCall[] = [];
  const out = handleOperation(OPENORGANISATIE, operation, payload, CONFIG, (c) => (calls.push(c), reply));
  return {out, calls};
}

describe("nl.ritense.openorganisatie@1", () => {
  it("declares in its manifest exactly what it serves", () => {
    expectManifestMatchesSpec(manifest, OPENORGANISATIE, pkg.version);
  });

  it("serves the medewerkers and organisatorische eenheden the PDCA app reads", () => {
    const listed = call("list", {resource: "medewerkers", query: {page: 2, pageSize: 50}});
    expect(listed.calls[0].url).toBe("http://openorganisatie.example:7506/organisatie/api/v0/medewerkers?page=2&pageSize=50");
    expect(listed.calls[0].headers.Authorization).toBe("Token secret-token");
    const {out, calls} = call("get", {resource: "medewerkers", uuid: UUID});
    expect(out).toMatchObject({status: "completed"});
    expect(calls[0].url).toBe(`http://openorganisatie.example:7506/organisatie/api/v0/medewerkers/${UUID}`);
    expect(call("list", {resource: "organisatorische-eenheid"}).calls[0].url)
      .toBe("http://openorganisatie.example:7506/organisatie/api/v0/organisatorische-eenheid");
  });

  it("refuses writes, the resources the app does not use and other filters", () => {
    expect(call("create", {resource: "medewerkers", body: {}}).out).toMatchObject({errorCode: "OPERATION_NOT_ALLOWED"});
    expect(call("update", {resource: "medewerkers", uuid: UUID, body: {}}).out).toMatchObject({errorCode: "OPERATION_NOT_ALLOWED"});
    expect(call("delete", {resource: "medewerkers", uuid: UUID}).out).toMatchObject({errorCode: "OPERATION_NOT_ALLOWED"});
    expect(call("get", {resource: "organisatorische-eenheid", uuid: UUID}).out).toMatchObject({errorCode: "OPERATION_NOT_ALLOWED"});
    for (const resource of ["teams", "functie", "functietype", "vestiging"]) {
      expect(call("list", {resource}).out).toMatchObject({errorCode: "UNKNOWN_RESOURCE"});
    }
    const {out, calls} = call("list", {resource: "medewerkers", query: {naam: "x"}});
    expect(out).toMatchObject({errorCode: "QUERY_NOT_ALLOWED"});
    expect(calls).toHaveLength(0);
  });

  it("reports an unreachable Open Organisatie", () => {
    const out = handleOperation(OPENORGANISATIE, "list", {resource: "medewerkers"}, CONFIG, () => ({
      status: 502,
      headers: {"content-type": "application/json"},
      body: {error: "http_request failed: ECONNREFUSED"},
    }));
    expect(out).toMatchObject({status: "error", errorCode: "OPENORGANISATIE_UNREACHABLE"});
  });
});
