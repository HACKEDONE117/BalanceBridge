import configparser
import json
import os
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from xml.sax.saxutils import escape as xml_escape

CONFIG_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "config.ini")

COMPANIES_XML = """<ENVELOPE>
  <HEADER><VERSION>1</VERSION><TALLYREQUEST>Export</TALLYREQUEST><TYPE>Collection</TYPE><ID>BBCompanies</ID></HEADER>
  <BODY><DESC><STATICVARIABLES><SVEXPORTFORMAT>$$SysName:XML</SVEXPORTFORMAT></STATICVARIABLES>
  <TDL><TDLMESSAGE><COLLECTION NAME="BBCompanies" ISINITIALIZE="Yes"><TYPE>Company</TYPE><FETCH>NAME</FETCH></COLLECTION></TDLMESSAGE></TDL>
  </DESC></BODY>
</ENVELOPE>"""

LEDGERS_XML_TEMPLATE = """<ENVELOPE>
  <HEADER><VERSION>1</VERSION><TALLYREQUEST>Export</TALLYREQUEST><TYPE>Collection</TYPE><ID>BBLedgers</ID></HEADER>
  <BODY><DESC><STATICVARIABLES><SVEXPORTFORMAT>$$SysName:XML</SVEXPORTFORMAT>{company_tag}</STATICVARIABLES>
  <TDL><TDLMESSAGE><COLLECTION NAME="BBLedgers" ISINITIALIZE="Yes"><TYPE>Ledger</TYPE><FETCH>NAME,PARENT</FETCH></COLLECTION></TDLMESSAGE></TDL>
  </DESC></BODY>
</ENVELOPE>"""


def load_or_setup_config():
    cfg = configparser.ConfigParser()
    if os.path.exists(CONFIG_FILE):
        cfg.read(CONFIG_FILE, encoding="utf-8")
        if cfg.has_section("agent") and cfg.get("agent", "agent_token", fallback="").strip():
            return cfg

    print("=== BalanceBridge Desktop Sync Agent Setup ===")
    cloud_url = input("Enter Cloud BalanceBridge Backend URL (e.g. https://your-app.com or http://localhost:8080): ").strip().rstrip("/")
    agent_token = input("Enter Pairing Token from BalanceBridge -> TallyPrime Settings: ").strip()
    tally_url = input("Enter Local TallyPrime URL [http://localhost:9000]: ").strip() or "http://localhost:9000"

    cfg["agent"] = {
        "cloud_url": cloud_url,
        "agent_token": agent_token,
        "tally_url": tally_url.rstrip("/"),
        "poll_seconds": "5",
    }
    with open(CONFIG_FILE, "w", encoding="utf-8") as f:
        cfg.write(f)
    print(f"Saved config to {CONFIG_FILE}\n")
    return cfg


def http_json(url, method="GET", payload=None, headers=None, timeout=15):
    hdrs = {"Content-Type": "application/json"}
    if headers:
        hdrs.update(headers)
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8", errors="replace"))


def post_tally_xml(tally_url, xml_body, timeout=20):
    req = urllib.request.Request(
        tally_url,
        data=xml_body.encode("utf-8"),
        headers={"Content-Type": "application/xml; charset=utf-8"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")


def extract_companies(xml_text):
    companies = []
    try:
        root = ET.fromstring(xml_text)
        for el in root.iter("COMPANY"):
            name = el.attrib.get("NAME") or (el.findtext("NAME") or "")
            name = name.strip()
            if name and name not in companies:
                companies.append(name)
    except Exception:
        pass
    return companies


def main():
    cfg = load_or_setup_config()
    cloud_url = cfg.get("agent", "cloud_url").rstrip("/")
    agent_token = cfg.get("agent", "agent_token").strip()
    tally_url = cfg.get("agent", "tally_url", fallback="http://localhost:9000").rstrip("/")
    poll_seconds = cfg.getint("agent", "poll_seconds", fallback=5)

    auth_headers = {"X-Agent-Token": agent_token}
    last_master_sync = 0
    configured_company = ""
    last_synced_signature = ""

    print(f"BalanceBridge Sync Agent started.")
    print(f"  Cloud : {cloud_url}")
    print(f"  Tally : {tally_url}")
    print("Press Ctrl+C to stop.\n")

    while True:
        try:
            now = time.time()
            # Sync ALL open companies and each company's ledgers every 30 seconds
            if now - last_master_sync >= 30:
                companies = []
                company_ledgers_map = {}
                try:
                    comp_xml = post_tally_xml(tally_url, COMPANIES_XML, timeout=5)
                    companies = extract_companies(comp_xml)

                    for comp in companies:
                        try:
                            comp_tag = f"<SVCURRENTCOMPANY>{xml_escape(comp)}</SVCURRENTCOMPANY>"
                            l_xml = post_tally_xml(tally_url, LEDGERS_XML_TEMPLATE.format(company_tag=comp_tag), timeout=12)
                            if l_xml:
                                company_ledgers_map[comp] = l_xml
                        except Exception as le:
                            print(f"[Ledger Sync Warning] Could not fetch ledgers for '{comp}': {le}")

                    sig = "|".join(sorted(company_ledgers_map.keys()))
                    if sig != last_synced_signature:
                        print(f"[Ledger Sync] Synced {len(company_ledgers_map)} firm(s): {list(company_ledgers_map.keys())}")
                        last_synced_signature = sig
                except Exception as te:
                    print(f"[Tally offline] {te}")

                # Keep backward compatibility fields alongside full per-company map
                primary_company = ""
                primary_ledgers_xml = ""
                if configured_company and configured_company in company_ledgers_map:
                    primary_company = configured_company
                    primary_ledgers_xml = company_ledgers_map[configured_company]
                elif companies and companies[0] in company_ledgers_map:
                    primary_company = companies[0]
                    primary_ledgers_xml = company_ledgers_map[companies[0]]

                hb = http_json(
                    f"{cloud_url}/api/integrations/tally/agent/heartbeat",
                    method="POST",
                    payload={
                        "companies": companies,
                        "ledgersXml": primary_ledgers_xml,
                        "ledgersCompanyName": primary_company,
                        "companyLedgersXmlMap": company_ledgers_map,
                    },
                    headers=auth_headers,
                )
                new_configured = (hb.get("companyName") or "").strip()
                if new_configured and new_configured.lower() != configured_company.lower():
                    configured_company = new_configured
                last_master_sync = now

            # Poll for queued push jobs (also detects target company changes within 5s)
            job = http_json(f"{cloud_url}/api/integrations/tally/agent/next-job", method="GET", headers=auth_headers)
            poll_company = (job.get("companyName") or "").strip()
            if poll_company and poll_company.lower() != configured_company.lower():
                configured_company = poll_company
                print(f"[Cloud] Target company changed to: '{configured_company}' — syncing its ledgers now...")
                last_master_sync = 0
                continue
            if job.get("hasJob"):
                job_id = job["jobId"]
                payload_xml = job.get("payloadXml", "")
                print(f"[Job {job_id}] Executing in TallyPrime...")
                try:
                    tally_resp = post_tally_xml(tally_url, payload_xml, timeout=30)
                    res = http_json(
                        f"{cloud_url}/api/integrations/tally/agent/jobs/{job_id}/complete",
                        method="POST",
                        payload={"transportSuccess": True, "responseXml": tally_resp},
                        headers=auth_headers,
                    )
                    print(f"[Job {job_id}] Done -> {res.get('status')}: {res.get('message')}")
                except Exception as te:
                    http_json(
                        f"{cloud_url}/api/integrations/tally/agent/jobs/{job_id}/complete",
                        method="POST",
                        payload={"transportSuccess": False, "errorMessage": str(te)},
                        headers=auth_headers,
                    )
                    print(f"[Job {job_id}] Failed -> {te}")
        except urllib.error.HTTPError as he:
            print(f"[Cloud HTTP {he.code}] {he.read().decode('utf-8', errors='replace')}")
        except Exception as e:
            print(f"[Agent Error] {e}")

        time.sleep(poll_seconds)


if __name__ == "__main__":
    main()
