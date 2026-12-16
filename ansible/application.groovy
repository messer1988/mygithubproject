pipeline {
    agent any
    /********************************************************************
     * 🌍 GLOBAL ENV
     ********************************************************************/
    environment {
    }

    /********************************************************************
     * 🧩 PARAMETERS
     ********************************************************************/
    parameters {
        booleanParam(name: 'Deploy_ansible', defaultValue: false, description: 'Сценарий установки на linux server')
    }
    /********************************************************************
     * ⚙️ OPTIONS
     ********************************************************************/
    options {
        disableConcurrentBuilds()
        ansiColor('xterm')
        timestamps()
    }
    stage('Ansible Ping') {
        when {
            expression {
                params.Deploy_ansible == true
            }
        }
    }

        options {
            timeout(time: 2, unit: 'MINUTES')
        }

        steps {
            dir('ansible') {
                sh '''
                ansible --version

                ansible-playbook \
                    -i inventory/hosts.yaml \
                    playbooks/ping.yaml
            '''
            }
        }
    }